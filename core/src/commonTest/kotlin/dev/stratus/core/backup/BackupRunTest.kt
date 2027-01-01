package dev.stratus.core.backup

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.stratus.core.dav.DavClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import dev.stratus.core.server.Server
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private class RollOf(
    assets: List<Asset>,
    var access: MediaAccess = MediaAccess.Full,
) : AssetSource {
    /** What the library stopped showing after it was listed. */
    val hidden = mutableSetOf<String>()
    override suspend fun holds(localId: String) = localId !in hidden
    /** Added to by a test, for what appears between passes. */
    val photos = assets.toMutableList()
    val askedFor = mutableListOf<Set<String>>()
    val boundedBy = mutableListOf<Long>()
    override suspend fun access() = access
    override suspend fun sources() = emptyList<MediaSource>()
    override suspend fun assets(from: Set<String>, addedAfterEpochMs: Long): List<Asset> {
        askedFor += from
        boundedBy += addedAfterEpochMs
        // The bound as both platforms apply it: no bound at zero, and a
        // photograph whose arrival is unknown is never skipped by one.
        return photos.filter { addedAfterEpochMs <= 0 || it.addedAtEpochMs <= 0 || it.addedAtEpochMs > addedAfterEpochMs }
    }
    override suspend fun open(localId: String, part: AssetPart, from: Long): RawSource =
        Buffer().apply { write(ByteArray(10), 0, 10) }
}

/** Everything the log said, with the end of a pass in its place among it. */
private class Collected : LogSink {
    val lines = mutableListOf<String>()
    val passes = mutableListOf<List<String>>()
    override fun line(text: String) { lines += text }
    override fun pass(summary: String, trail: List<String>) { passes += trail }
}

private class Always(private val outcome: UploadOutcome) : Transport {
    override val resumable = false
    override suspend fun send(
        target: UploadTarget,
        resume: Resume?,
        body: UploadBody,
        begun: suspend (Resume) -> Unit,
    ): UploadOutcome = outcome
}

class BackupRunTest {

    private val database = BackupDatabase(BundledSQLiteDriver().open(":memory:"))
    private val instance = Server("https://host/dav/", "edu", sources = setOf("Camera"))

    private fun asset(day: Int, addedAt: Long = utcMillis(2026, 9, day)) =
        Asset("local-$day", utcMillis(2026, 9, day), addedAt, "IMG_$day.HEIC", 10)

    /** A server with nothing on it, which is what a first pass meets. */
    private fun emptyServer() = MockEngine { respond("", HttpStatusCode.NotFound) }

    private suspend fun run(
        roll: RollOf,
        outcome: UploadOutcome = UploadOutcome.Done("etag"),
        engine: MockEngine = emptyServer(),
        sink: LogSink = Collected(),
        metered: Boolean = false,
        directories: DirectoryMaker = DirectoryMaker { },
        transport: Transport = Always(outcome),
        network: Network = Network { metered },
        handOverAtMost: HandOverBudget? = null,
    ): BackupRun {
        database.migrate()
        return BackupRun(
            source = roll,
            prepareFor = {
                val layout = RemoteLayout(Server.DEFAULT_BACKUP_ROOT)
                val cache = database.cache()
                ServerBackup(
                    queue = UploadQueue(
                        layout = layout,
                        pending = database.pending(),
                        cache = cache,
                        source = roll,
                        transport = transport,
                        directories = directories,
                    ),
                    index = BackupIndex(layout, cache, DavClient(HttpClient(engine), "https://host/dav/")),
                    mark = database.mark(),
                )
            },
            journalFor = { database.journal() },
            logFor = { BackupLog(it.baseUrl, sink) },
            network = network,
            handOverAtMost = handOverAtMost,
        )
    }

    @Test
    fun queuesWhatIsMissingAndSendsIt() = runTest {
        val roll = RollOf(listOf(asset(1), asset(2)))
        val report = run(roll).once(instance)

        assertEquals(2, report.queued)
        assertEquals(2, report.uploaded)
        assertEquals(StoppedBecause.NothingLeft, report.stopped)
    }

    @Test
    fun aPassTheSystemStopsSaysItHasEnded() = runTest {
        // A cancellation reaches none of the returns, and a journal left
        // running was a screen saying "Working" until some later pass ended
        // (stratus-app#230).
        val stopped = object : Transport {
            override val resumable = false
            override suspend fun send(
                target: UploadTarget,
                resume: Resume?,
                body: UploadBody,
                begun: suspend (Resume) -> Unit,
            ): UploadOutcome = throw kotlinx.coroutines.CancellationException("Job was cancelled")
        }
        val run = run(RollOf(listOf(asset(1))), transport = stopped)

        assertFailsWith<kotlinx.coroutines.CancellationException> { run.once(instance) }

        val journal = database.journal().read()!!
        assertFalse(journal.running, "was $journal")
        assertEquals(StoppedBecause.AskedTo, journal.outcome)
    }

    @Test
    fun looksOnlyWhereThisInstanceWasTold() = runTest {
        // Sources are per instance: everything to the NAS, only Camera to the VPS.
        val roll = RollOf(listOf(asset(1)))
        run(roll).once(instance)
        assertEquals(listOf(setOf("Camera")), roll.askedFor)
    }

    @Test
    fun saysSoWhenTheLibraryCannotBeRead() = runTest {
        // A refused permission is a state to report, not an empty camera roll --
        // which is what a backup silently doing nothing looks like.
        val roll = RollOf(listOf(asset(1)), access = MediaAccess.None)
        val report = run(roll).once(instance)

        assertEquals(StoppedBecause.NoAccessToTheLibrary, report.stopped)
        assertEquals(0, report.queued)
        assertEquals(emptyList(), roll.askedFor)
    }

    @Test
    fun stopsBetweenFilesWhenAskedTo() = runTest {
        // What the system reclaiming the app looks like. Nothing is lost by
        // stopping here because the queue is in the database.
        val roll = RollOf(listOf(asset(1), asset(2), asset(3)))
        var allowed = 2
        val report = run(roll).once(instance, keepGoing = { allowed-- > 0 })

        assertEquals(2, report.uploaded)
        assertEquals(StoppedBecause.AskedTo, report.stopped)
    }

    @Test
    fun doesNotClaimToHaveFinishedWhileWorkIsWaiting() = runTest {
        // Idle means nothing is runnable, not that nothing is left. A screen
        // saying "finished" over a backoff would be lying.
        val roll = RollOf(listOf(asset(1)))
        val report = run(roll, UploadOutcome.Failed(FailureKind.Transient, "timeout")).once(instance)

        assertEquals(StoppedBecause.WaitingToRetry, report.stopped)
        assertEquals(0, report.uploaded)
    }

    @Test
    fun workInTheSystemsHandsIsNotCalledWaitingToRetry() = runTest {
        // It is not waiting on us at all: on iOS a transfer outlives the pass
        // that started it, and telling somebody "waiting to retry" over a
        // backup that is running would be the wrong thing to say
        // (stratus-app#20).
        val roll = RollOf(listOf(asset(1), asset(2)))
        val report = run(roll, UploadOutcome.HandedOver("t-1")).once(instance)

        assertEquals(StoppedBecause.InFlight, report.stopped)
        assertEquals(2, report.handedOver)
        assertEquals(0, report.uploaded, "nothing has arrived yet, and the report must not pretend")
    }

    @Test
    fun countsWhatItGaveUpOn() = runTest {
        val roll = RollOf(listOf(asset(1)))
        val report = run(roll, UploadOutcome.Failed(FailureKind.Permanent, "rejected")).once(instance)

        assertEquals(1, report.failed)
        // Still outstanding, because somebody has to be told about it.
        assertEquals(StoppedBecause.WaitingToRetry, report.stopped)
    }

    @Test
    fun reportsEveryStepToWhoeverIsWatching() = runTest {
        // The status screen in #21 is built out of exactly this.
        val seen = mutableListOf<QueueStep>()
        run(RollOf(listOf(asset(1)))).once(instance, onStep = { seen += it })

        assertTrue(seen.any { it is QueueStep.Uploaded }, seen.toString())
        assertTrue(seen.last() is QueueStep.Idle, seen.toString())
    }

    @Test
    fun theSecondPassOnlyLooksAtWhatArrivedAfterTheFirst() = runTest {
        val roll = RollOf(listOf(asset(1), asset(2)))
        val run = run(roll)
        run.once(instance)
        run.once(instance)

        // The first pass looks at everything, and the second starts a day
        // before where it stopped: a phone with forty thousand photographs
        // should not read all of them to find the three that are new.
        assertEquals(0L, roll.boundedBy.first())
        assertEquals(utcMillis(2026, 9, 2) - BackupRun.LOOK_BACK_MS, roll.boundedBy.last())
    }

    @Test
    fun somethingThatAppearsAfterTheMarkPassedItIsStillSent() = runTest {
        // stratus-app#231: a video inserted when recording starts is hidden
        // until it stops, and a pass another photograph started meanwhile moves
        // the mark past it. Without the look-back it was never seen again.
        val roll = RollOf(listOf(asset(2, addedAt = utcMillis(2026, 9, 2, 12))))
        val run = run(roll)
        run.once(instance)

        roll.photos += asset(3, addedAt = utcMillis(2026, 9, 2, 11))
        val report = run.once(instance)

        assertEquals(1, report.uploaded, "bounded by ${roll.boundedBy}")
    }

    @Test
    fun withPartOfTheLibraryInViewThereIsNoBoundAndItDoesNotMove() = runTest {
        // stratus-app#342: what is in view was chosen by hand, and choosing an
        // older photograph later has to find it.
        val roll = RollOf(listOf(asset(5)))
        val run = run(roll)
        run.once(instance)
        val mark = database.mark().read()

        roll.access = MediaAccess.Partial
        roll.photos += asset(3)
        assertEquals(1, run.once(instance).uploaded)
        assertEquals(0L, roll.boundedBy.last())
        assertEquals(mark, database.mark().read())
    }

    @Test
    fun whatIsDroppedUnseenIsFoundAgainOnceEverythingIsInView() = runTest {
        val roll = RollOf(listOf(asset(5)))
        run(roll).once(instance)

        // Chosen, listed, and then taken out of what the app may see.
        roll.access = MediaAccess.Partial
        roll.photos += asset(3)
        roll.hidden += "local-3"
        val refused = run(roll, UploadOutcome.Failed(FailureKind.Transient, "gone")).once(instance)
        assertEquals(StoppedBecause.NothingLeft, refused.stopped)
        assertEquals(0L, database.mark().read())

        roll.access = MediaAccess.Full
        roll.hidden.clear()
        assertEquals(1, run(roll).once(instance).uploaded)
        assertTrue(database.mark().read() > 0)
    }

    @Test
    fun theBoundStopsAtTheOldestThingStillOwed() = runTest {
        // A photograph that will not send holds the bound behind it, or the
        // next pass enumerates past it and nobody ever tries it again.
        val roll = RollOf(listOf(asset(1), asset(2)))
        val run = run(roll, UploadOutcome.Failed(FailureKind.Permanent, "refused"))
        run.once(instance)
        run.once(instance)

        assertEquals(utcMillis(2026, 9, 1) - 1 - BackupRun.LOOK_BACK_MS, roll.boundedBy.last())
    }

    @Test
    fun narratesWhatItSentAndHowMuchIsBehindIt() = runTest {
        // The question a count alone cannot answer: forty files re-sent every
        // six hours and forty new ones look the same from the outside.
        val log = Collected()
        val mine = instance.copy(baseUrl = "https://${BackupLog.NARRATED_HOST}/")
        run(RollOf(listOf(asset(1), asset(2))), sink = log).once(mine)

        val lines = log.lines
        assertTrue(lines.any { it.startsWith("pass began: 2 seen, 2 queued") }, lines.toString())
        // Newest first, so the second day's photograph goes with one behind it.
        assertTrue(lines.any { "IMG_2" in it && "1 left" in it }, lines.toString())
        assertTrue(lines.any { "IMG_1" in it && "0 left" in it }, lines.toString())
        assertTrue(lines.any { it.startsWith("pass ended NothingLeft: 2 sent") }, lines.toString())
    }

    @Test
    fun aPassIsOneThingToReportAndNotAHundred() = runTest {
        // What goes to Sentry on Android: one event an ending, carrying every
        // line of the pass that ended. A line is not an event.
        val log = Collected()
        val mine = instance.copy(baseUrl = "https://${BackupLog.NARRATED_HOST}/")
        run(RollOf(listOf(asset(1), asset(2))), sink = log).once(mine)

        assertEquals(1, log.passes.size, log.passes.toString())
        assertEquals(log.lines, log.passes.single(), "the trail is what was said, in order")
    }

    // ---- Not on somebody's data plan (stratus-app#133) --------------------

    @Test
    fun onMobileDataItQueuesWhatIsNewAndSendsNoneOfIt() = runTest {
        // Both halves matter. Parking without queueing would leave the screen
        // saying nothing is waiting while the camera roll fills up, and
        // looking at the camera roll costs no data at all.
        val roll = RollOf(listOf(asset(1), asset(2)))
        val run = run(roll, metered = true)
        // A phone that has settled something, so there is no walk to make.
        database.cache().add(listOf("/elsewhere/x.jpg"))
        val report = run.once(instance)

        assertEquals(StoppedBecause.WaitingForWifi, report.stopped)
        assertEquals(2, report.queued)
        assertEquals(0, report.uploaded)
    }

    @Test
    fun aColdStartOnMobileDataDoesNotWalkTheServer() = runTest {
        // stratus-app#235: the walk is a listing per month, megabytes for a
        // large camera roll, and it ran before the connection was asked about.
        val asked = mutableListOf<String>()
        val engine = MockEngine { request ->
            asked += request.method.value
            respond("", HttpStatusCode.NotFound)
        }
        val report = run(RollOf(listOf(asset(1), asset(2))), engine = engine, metered = true).once(instance)

        assertEquals(StoppedBecause.WaitingForWifi, report.stopped)
        assertEquals(emptyList(), asked, "the server was asked over mobile data")
        assertEquals(0, report.queued)
    }

    @Test
    fun wifiLostHalfwayParksThePass() = runTest {
        // stratus-app#235: asked once a pass, a pass that began on wifi sent
        // the rest of the queue over mobile data when it left.
        var metered = false
        val sent = mutableListOf<String>()
        val transport = object : Transport {
            override val resumable = false
            override suspend fun send(
                target: UploadTarget,
                resume: Resume?,
                body: UploadBody,
                begun: suspend (Resume) -> Unit,
            ): UploadOutcome {
                sent += target.path
                metered = true
                return UploadOutcome.Done("etag")
            }
        }
        val run = run(RollOf(listOf(asset(1), asset(2), asset(3))), transport = transport, network = Network { metered })
        val report = run.once(instance)

        assertEquals(StoppedBecause.WaitingForWifi, report.stopped)
        assertEquals(1, sent.size, "sent $sent")
        assertEquals(1, report.uploaded)
    }

    @Test
    fun theSamePassOnWifiSendsWhatIsWaiting() = runTest {
        val roll = RollOf(listOf(asset(1), asset(2)))
        val report = run(roll, metered = false).once(instance)

        assertEquals(StoppedBecause.NothingLeft, report.stopped)
        assertEquals(2, report.uploaded)
    }

    @Test
    fun aServerThatWasToldToUseMobileDataUsesIt() = runTest {
        // The setting is the server's, so the same metered connection is a
        // park for one and an ordinary pass for another.
        val roll = RollOf(listOf(asset(1)))
        val report = run(roll, metered = true).once(instance.copy(onlyOnWifi = false))

        assertEquals(StoppedBecause.NothingLeft, report.stopped)
        assertEquals(1, report.uploaded)
    }

    @Test
    fun aServerThatIsNotAnsweringEndsThePassRatherThanEveryFile() = runTest {
        // The next file would ask the same silent server, so going on is one
        // timeout per photograph instead of one per outage -- and every one of
        // them charged to a file that was never refused (stratus-app#134).
        val log = Collected()
        val roll = RollOf(listOf(asset(1), asset(2), asset(3)))
        val report = run(
            roll,
            sink = log,
            directories = DirectoryMaker { throw IllegalStateException("Request timeout has expired") },
        ).once(instance.copy(baseUrl = "https://${BackupLog.NARRATED_HOST}/"))

        assertEquals(StoppedBecause.WaitingToRetry, report.stopped)
        assertEquals(0, report.uploaded)
        // WaitingToRetry is what asks the system to come back sooner.
        assertTrue(
            log.lines.any { it.startsWith("the server is not answering") },
            "said ${log.lines}",
        )
    }

    @Test
    fun saysNothingAtAllAboutAnybodyElsesPhotographs() = runTest {
        // The whole privacy story of the log: the filenames are somebody's
        // camera roll, and one address asked for them.
        val log = Collected()
        run(RollOf(listOf(asset(1))), sink = log).once(instance)

        assertEquals(emptyList(), log.lines)
        assertEquals(emptyList(), log.passes)
    }

    @Test
    fun aPhotographWithNoAddedDateFreezesTheBound() = runTest {
        // Which is every iOS below 26, where PhotoKit has no such thing to
        // report. The bound decides nothing, so standing still is only slower.
        val roll = RollOf(listOf(asset(1, addedAt = 0), asset(2)))
        val run = run(roll)
        run.once(instance)
        run.once(instance)

        assertEquals(listOf(0L, 0L), roll.boundedBy)
    }

    // ---- What is left in the system's hands (stratus-app#233) -------------

    private val handsOver = object : Transport {
        override val resumable = false
        var tickets = 0
        override suspend fun send(
            target: UploadTarget,
            resume: Resume?,
            body: UploadBody,
            begun: suspend (Resume) -> Unit,
        ): UploadOutcome = UploadOutcome.HandedOver("t-${++tickets}")
    }

    @Test
    fun aPassHandsOverNoMoreThanItsBudget() = runTest {
        // With nothing to stop it, a first backup on iOS spooled the whole
        // camera roll into tmp and opened an upload per photograph.
        val roll = RollOf((1..5).map { asset(it) })
        val run = run(roll, transport = handsOver, handOverAtMost = HandOverBudget(files = 2, bytes = 1_000))

        val first = run.once(instance)
        assertEquals(StoppedBecause.InFlight, first.stopped)
        assertEquals(2, first.handedOver)

        // What a pass before left in flight counts against the next.
        val second = run.once(instance)
        assertEquals(0, second.handedOver)
        assertEquals(StoppedBecause.InFlight, second.stopped)
    }

    @Test
    fun aTopUpWithRowsReadyDrainsThemWithoutLookingAtTheCameraRoll() = runTest {
        // stratus-app#315: the relaunch to report a transfer enumerated the
        // whole library first, inside the twenty seconds it has.
        val roll = RollOf((1..5).map { asset(it) })
        val run = run(roll, transport = handsOver, handOverAtMost = HandOverBudget(files = 2, bytes = 1_000))
        run.once(instance)
        val listed = roll.boundedBy.size
        val mark = database.mark().read()

        // One of the two came back, so there is room for one and three rows ready.
        database.pending().all().first { it.ticket != null }.let { database.pending().remove(it.path) }
        val topUp = run.once(instance, look = false)
        assertEquals(1, topUp.handedOver)
        assertEquals(listed, roll.boundedBy.size)
        assertEquals(mark, database.mark().read())

        // With nothing ready it looks after all, since that is how it finds some.
        database.pending().all().forEach { database.pending().remove(it.path) }
        run.once(instance, look = false)
        assertEquals(listed + 1, roll.boundedBy.size)
    }

    @Test
    fun theBudgetInBytesStillLetsOneLargeFileThrough() = runTest {
        // Each asset is ten bytes. Against five, one goes because nothing else
        // is in flight -- or a video larger than the budget would never go --
        // and the next waits for it.
        val roll = RollOf((1..3).map { asset(it) })
        val report = run(roll, transport = handsOver, handOverAtMost = HandOverBudget(files = 8, bytes = 5)).once(instance)

        assertEquals(1, report.handedOver)
        assertEquals(StoppedBecause.InFlight, report.stopped)
    }

    @Test
    fun withNoBudgetEverythingIsHandedOver() = runTest {
        // Android hands nothing over and passes no budget; the loop is as it was.
        val roll = RollOf((1..5).map { asset(it) })
        val report = run(roll, transport = handsOver).once(instance)

        assertEquals(5, report.handedOver)
    }
}