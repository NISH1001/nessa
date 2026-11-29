package dev.nish.nessa.history

import dev.nish.nessa.data.RobotChoiceStore
import dev.nish.nessa.data.pickRobot
import dev.nish.nessa.data.plainText
import dev.nish.nessa.whisker.Pet
import dev.nish.nessa.whisker.Robot
import dev.nish.nessa.whisker.WhiskerApi
import dev.nish.nessa.whisker.WhiskerException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

fun Robot.toReading(at: Instant) = RobotReading(
    at = at,
    drawerPercent = state?.dfiLevelPercent,
    litterPercent = state?.litterLevelPercent,
    litterLabel = state?.globeLitterLevelIndicator,
    sleeping = state?.isSleeping,
    powerOn = state?.powerStatus?.let { it == "On" },
    cycles = state?.odometerCleanCycles,
)

/** Copies Whisker's history into the phone's database, newest first, stopping where it caught up. */
/** Remembers whether the first full copy of Whisker's history has finished. */
interface SyncProgress {
    suspend fun backfillDone(): Boolean
    suspend fun markBackfillDone()
    /** Whisker's own estimate of her weight in pounds, as last fetched. */
    fun whiskerWeight(): Flow<Double?>
    suspend fun setWhiskerWeight(lb: Double)
}

/**
 * The pet the litter box belongs to: the one Whisker matched to the latest visit, or the only active pet.
 * With several pets and no visit to go by, none: a wrong cat's weight is worse than no weight.
 */
fun pickPet(pets: List<Pet>, latestVisitPetIds: List<String>): Pet? =
    pets.firstOrNull { it.petId in latestVisitPetIds } ?: pets.filter { it.isActive != false }.singleOrNull()

class HistorySync(
    private val api: WhiskerApi,
    private val choice: RobotChoiceStore,
    private val store: HistoryStore,
    private val progress: SyncProgress,
    private val now: () -> Instant = Instant::now,
) {
    private val mutex = Mutex()

    /** Whisker's own estimate of her weight, used to anchor the insights' usual weight. */
    val whiskerWeight: Flow<Double?> get() = progress.whiskerWeight()

    /** Returns null when it worked, or a short reason when it didn't. Stored rows are never lost. */
    suspend fun sync(): String? = mutex.withLock {
        try {
            val robot = pickRobot(api.robots(), choice.load()) ?: return@withLock "No Litter-Robot found on this account"
            store.addReading(robot.toReading(now()))
            val caughtUp = progress.backfillDone()
            var offset = 0
            var reachedEnd = false
            var latestPetIds: List<String>? = null
            while (offset < LIMIT) {
                val page = api.activities(robot.serial, limit = PAGE, offset = offset)
                if (latestPetIds == null) latestPetIds = page.firstOrNull { it.type == "PET_VISIT" && it.petIds.isNotEmpty() }?.petIds
                val added = store.addActivities(page.mapNotNull { it.toStored() })
                offset += page.size
                if (page.size < PAGE) { reachedEnd = true; break }
                // Once the full history is in, a page with nothing new means the rest is stored too.
                // Before that, keep going: an earlier first copy may have been cut off partway.
                if (caughtUp && added == 0) break
            }
            if (!caughtUp && (reachedEnd || offset >= LIMIT)) progress.markBackfillDone()
            // A hiccup at the pet service shouldn't fail the sync; the last estimate is kept.
            try {
                pickPet(api.pets(), latestPetIds.orEmpty())?.weight?.takeIf { it > 0 }?.let { progress.setWhiskerWeight(it) }
            } catch (e: WhiskerException.NeedsReconnect) {
                throw e
            } catch (e: WhiskerException) {
            }
            null
        } catch (e: WhiskerException) {
            e.plainText()
        }
    }

    private companion object {
        const val PAGE = 100
        const val LIMIT = 2000
    }
}
