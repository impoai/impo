package ai.impo.client

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class VoiceNoteTest {
    private class Recordings(private val directory: File) : VoiceRecordings {
        val clips = mutableListOf<VoiceClip>()
        @Volatile var full = false
        @Volatile var broken = false
        @Volatile var encoding: CompletableDeferred<Unit>? = null
        fun file(recording: VoiceRecording) = File(directory, recording.file.id)
        override suspend fun save(recording: VoiceRecording, audio: ByteArray) {
            if (full) throw IOException("No space left")
            file(recording).writeBytes(audio)
        }
        override suspend fun encode(recording: VoiceRecording): VoiceClip {
            encoding?.await()
            if (broken) throw IllegalStateException("No codec")
            val source = file(recording)
            if (!source.isFile) throw MissingOutgoingAttachment()
            return VoiceClip.of(source.readBytes() + clips.size.toByte(), recording.durationMs, recording.text).also { clips += it }
        }
        override suspend fun release(recording: VoiceRecording) { file(recording).delete() }
    }

    private val audio = byteArrayOf(0, 1, -1, 42)
    private val clip = VoiceClip.of(audio, 3_200)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()
    private val posts = LinkedBlockingQueue<RecordedRequest>()
    private val answers = ArrayDeque<MockResponse>()
    private val directory = Files.createTempDirectory("impo-voice-note").toFile()
    private val recordings = Recordings(Files.createTempDirectory("impo-voice-recordings").toFile())
    private val unsaved = UnsavedVoices()
    @Volatile private var recovering = false
    @Volatile private var online = true
    @Volatile private var history = page()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method != "POST") return MockResponse().setBody(history)
                posts.add(request)
                return synchronized(answers) { answers.removeFirstOrNull() } ?: accepted()
            }
        }
    }
    @After fun clean() { scope.cancel(); server.shutdown(); directory.deleteRecursively(); recordings.file(recording()).parentFile.deleteRecursively() }

    private fun page(messages: String = "") =
        """{"conversationId":"main","messages":[$messages],"activeSubmissions":[],"hasMore":false,"nextAfterSequence":0,"nextBeforeSequence":0}"""
    private fun accepted(text: String = "See you at seven") = MockResponse().setResponseCode(201).setBody("""{"messageId":"saved","sequence":1,"text":"$text"}""")
    private fun refused(code: Int, error: String) = MockResponse().setResponseCode(code).setBody("""{"error":{"code":"$error","message":"No."}}""")
    private fun answer(response: MockResponse) { synchronized(answers) { answers.addLast(response) } }
    private fun client() = ImpoClient(server.url("/").newBuilder().host("127.0.0.1").build().toString(), StaticTokenProvider("token", "alice"), true, owner = "smiths")
    private fun session(store: ConversationOutboxStore) = ConversationSession(client(), "alice", store = store, scope = scope,
        accountRecovering = { recovering }, voices = recordings, unsavedVoices = unsaved, online = { online }, sendRetryDelays = listOf(10L, 20L, 40L))
    private fun recording(text: String? = null) = VoiceRecording(OutgoingAttachments("origin", "smiths",
        listOf(OutgoingAttachment(UUID.randomUUID().toString(), "voice.wav", "audio/wav", audio.size))), 3_200, text)
    private suspend fun ConversationSession.speak(voice: VoiceRecording = recording(), attachmentIds: List<String> = emptyList(), files: List<DeliveredFile> = emptyList()) {
        if (keepVoice(voice, audio, attachmentIds, files)) deliverQueued()
    }
    private val ConversationSession.row get() = state.value.outgoing.single()
    private suspend fun until(check: () -> Boolean) = withTimeout(2_000) { while (!check()) delay(5) }
    private fun assertNothingPosted() = assertNull(posts.poll(200, TimeUnit.MILLISECONDS))
    private fun post() = checkNotNull(posts.poll(2, TimeUnit.SECONDS))
    private fun json(body: String) = ProtocolJson.parseToJsonElement(body).jsonObject
    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
    private fun message(part: String, role: String = "user", text: String = "See you at seven") = ProtocolJson.decodeFromString<ConversationMessage>(
        """{"id":"m1","role":"$role","sequence":1,"text":"$text","status":"completed","parts":[$part]}""")
    private fun part(fileId: String = "\"upload_clip\"", duration: String = "3200", size: String = "4096") =
        """{"type":"data-impo-voice","data":{"fileId":$fileId,"durationMs":$duration,"mediaType":"audio/mp4","sizeBytes":$size}}"""

    @Test fun aGroupVoiceMessageSendsItsAudioLengthAndKnownWords() = runBlocking {
        client().sendGroupVoiceMessage(VoiceClip.of(audio, 3_200, " See you at seven ").command(MessageCommand.create("See you at seven")))
        val request = post()
        assertEquals("/api/v1/family/main-chat/voice-messages", request.path)
        val body = json(request.body.readUtf8())
        assertEquals(setOf("clientMessageId", "audio", "mimeType", "keepAudio", "durationMs", "text"), body.keys)
        assertTrue(body.getValue("keepAudio").jsonPrimitive.boolean)
        assertEquals(3_200, body.getValue("durationMs").jsonPrimitive.int)
        assertEquals("audio/mp4", body.string("mimeType"))
        assertEquals("See you at seven", body.string("text"))
        assertArrayEquals(audio, Base64.getDecoder().decode(body.string("audio")))
    }

    @Test fun withoutWordsTheServerTranscribesTheClip() = runBlocking {
        client().sendGroupVoiceMessage(clip.command(MessageCommand.create(VoiceNote.WORDLESS)))
        assertEquals(setOf("clientMessageId", "audio", "mimeType", "keepAudio", "durationMs"), json(post().body.readUtf8()).keys)
    }

    @Test fun olderVoiceCommandsKeepTheirBody() = runBlocking {
        client().sendGroupVoiceMessage(savedVoiceCommand(audio = audio))
        assertEquals(setOf("clientMessageId", "audio", "mimeType"), json(post().body.readUtf8()).keys)
    }

    @Test fun theAgentNeverReceivesARecording() = runBlocking {
        val command = clip.command(MessageCommand.create("Hello"))
        for (route in MainChatRoute.entries) {
            try { client().sendVoiceMessage(command, route = route); fail("$route") } catch (_: IllegalArgumentException) {}
        }
        val chat = session(MemoryConversationOutboxStore())
        for (route in MainChatRoute.entries - MainChatRoute.Members) {
            try { chat.send("Hello", route = route, clip = clip); fail("$route") } catch (_: IllegalArgumentException) {}
            try { OutboxEntry(PendingMessage("alice", MessageCommand.create("Hello")), route = route, clip = clip); fail("$route") } catch (_: IllegalArgumentException) {}
            try { OutboxEntry(PendingMessage("alice", MessageCommand.create("Hello")), route = route, recording = recording()); fail("$route") } catch (_: IllegalArgumentException) {}
        }
        assertNothingPosted()
        chat.close()
    }

    @Test fun aClipIsAShortMp4WithUsableWords() {
        assertArrayEquals(audio, clip.bytes())
        assertNull(VoiceClip.of(audio, 1_000, "  ").text)
        assertEquals("audio/m4a", VoiceClip.of(audio, VoiceClip.MAX_DURATION_MS, mimeType = "audio/m4a").mimeType)
        for (invalid in listOf<() -> Unit>(
            { VoiceClip.of(audio, 0) },
            { VoiceClip.of(audio, VoiceClip.MAX_DURATION_MS + 1) },
            { VoiceClip.of(audio, 1_000, mimeType = "audio/wav") },
            { VoiceClip.of(byteArrayOf(), 1_000) },
            { savedVoiceCommand().copy(durationMs = 1_000) },
            { savedVoiceCommand().copy(text = "Words") },
            { savedVoiceCommand().copy(keepAudio = true) },
            { recording(" ") },
            { recording().copy(durationMs = 0) },
            { recording().let { it.copy(source = it.source.copy(ownerId = null)) } },
        )) assertThrows(IllegalArgumentException::class.java) { invalid() }
        assertFalse(clip.toString().contains(clip.audio))
    }

    @Test fun aMessageReadsItsVoicePart() {
        val note = checkNotNull(message(part()).voiceNote)
        assertEquals(VoiceNote("upload_clip", 3_200, "audio/mp4", 4_096), note)
        assertEquals("upload_clip", note.file.fileId)
        assertEquals("the clip is not one of the message's files", emptyList<DeliveredFile>(), message(part()).files)
        assertEquals("the clip counts as in use", setOf("upload_clip"), message(part()).referencedFiles())
        assertNull(message(part(), role = "assistant").voiceNote)
        for (broken in listOf(part(fileId = "\"elsewhere\""), part(fileId = "7"), part(duration = "0"), part(duration = "\"3200\""), part(size = "0"),
            """{"type":"data-impo-voice"}""", """{"type":"data-impo-voice","data":[]}""", """{"type":"data-instant-file"}"""))
            assertNull(broken, message(broken).voiceNote)
    }

    @Test fun theWordlessMarkIsNeverShownAsWords() {
        assertEquals("", VoiceNote.words(" 🎤 "))
        assertEquals("See you", VoiceNote.words(" See you "))
        val word = { kind: String -> "[$kind]" }
        assertEquals("[voice]", lastMessageLine("voice", "🎤", word))
        assertEquals("[voice] See you", lastMessageLine("voice", "See you", word))
        assertEquals("voice", lastMessageContent(message(part()))?.first)
        assertEquals("a typed microphone stays a message", "🎤", lastMessageLine("text", "🎤", word))
    }

    @Test fun aReleasedRecordingIsASavedRowBeforeItIsEncoded() = runBlocking {
        val encoding = CompletableDeferred<Unit>().also { recordings.encoding = it }
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        val voice = recording("See you at seven")
        val sending = scope.launch { chat.speak(voice) }
        until { runBlocking { store.loadAll("alice", null) }.isNotEmpty() }
        assertEquals("preparing", chat.row.delivery.phase)
        assertEquals("See you at seven", chat.row.delivery.text)
        assertEquals(voice, chat.row.recording)
        assertNull(chat.row.voice)
        assertTrue(chat.row.spoken)
        assertEquals(voice, store.loadAll("alice", null).single().recording)
        assertArrayEquals(audio, recordings.file(voice).readBytes())
        assertNothingPosted()
        encoding.complete(Unit)
        val body = json(post().body.readUtf8())
        assertEquals(recordings.clips.single().audio, body.string("audio"))
        assertEquals("See you at seven", body.string("text"))
        sending.join()
        assertEquals("accepted", chat.row.delivery.phase)
        assertFalse("the original leaves this device once the Group has it", recordings.file(voice).exists())
        assertTrue(store.loadAll("alice", null).isEmpty())
        chat.close()
    }

    @Test fun aLostAnswerSendsTheSameClipAgainWithTheSameId() = runBlocking {
        answer(refused(503, "service_unavailable"))
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        chat.speak()
        val first = post().body.readUtf8()
        assertEquals(first, post().body.readUtf8())
        assertEquals("accepted", chat.row.delivery.phase)
        assertEquals("the row can still play what was sent", recordings.clips.single(), chat.row.voice)
        val receipt = store.loadDeliveries("alice", null).single()
        assertNull("the saved receipt does not keep the audio", receipt.clip)
        assertNull(receipt.recording)
        chat.close()
    }

    @Test fun aClipWaitsOfflineAndSurvivesARestart() = runBlocking {
        online = false
        answer(refused(503, "service_unavailable"))
        val offline = session(FileConversationOutboxStore(directory))
        offline.speak()
        val first = post().body.readUtf8()
        assertEquals("preparing", offline.row.delivery.phase)
        offline.close()
        val relaunched = session(FileConversationOutboxStore(directory))
        relaunched.refresh()
        assertEquals(recordings.clips.single(), relaunched.row.voice)
        assertTrue(relaunched.row.spoken)
        online = true
        assertTrue(relaunched.deliverQueued())
        assertEquals("the restart sends the same body", first, post().body.readUtf8())
        relaunched.close()
    }

    @Test fun theAppMayEndBeforeTheRecordingIsEncoded() = runBlocking {
        recordings.encoding = CompletableDeferred()
        val voice = recording()
        val ended = session(FileConversationOutboxStore(directory))
        val sending = scope.launch { ended.speak(voice) }
        until { ended.state.value.unsentMessages == 1 }
        ended.close()
        sending.join()
        recordings.encoding = null
        assertNothingPosted()
        val relaunched = session(FileConversationOutboxStore(directory))
        relaunched.refresh()
        assertEquals(voice, relaunched.row.recording)
        assertArrayEquals(audio, recordings.file(voice).readBytes())
        assertTrue(relaunched.deliverQueued())
        assertEquals(recordings.clips.single().audio, json(post().body.readUtf8()).string("audio"))
        relaunched.close()
    }

    @Test fun aFailedEncodingKeepsItsRowAndRetrySendsOnlyThatMessage() = runBlocking {
        recordings.broken = true
        val chat = session(FileConversationOutboxStore(directory))
        val voice = recording()
        chat.speak(voice, listOf("photo"), listOf(DeliveredFile("upload_photo", "Photo.jpg", "image/jpeg", 9)))
        val failed = chat.row.delivery
        assertEquals(VoiceDelivery.NOT_ENCODED, failed.failureCode)
        assertTrue(failed.canRetry)
        assertTrue(VoiceDelivery.neverSent(failed))
        assertTrue(recordings.file(voice).exists())
        assertNothingPosted()
        chat.send("Later", listOf("later"), MainChatRoute.Members)
        assertEquals("a failed recording holds nothing back", "Later", json(post().body.readUtf8()).string("text"))
        recordings.broken = false
        chat.retry(failed.clientId)
        val body = json(post().body.readUtf8())
        assertEquals(failed.clientId, body.string("clientMessageId"))
        assertEquals(listOf("photo"), body.getValue("attachmentIds").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("accepted", chat.state.value.outgoing.first { it.delivery.clientId == failed.clientId }.delivery.phase)
        assertFalse(recordings.file(voice).exists())
        chat.close()
    }

    @Test fun aRefusedRecordingKeepsItsRowAndItsBytes() = runBlocking {
        for ((status, error) in listOf(403 to "forbidden", 404 to "not_found")) {
            answer(refused(status, error))
            val store = MemoryConversationOutboxStore()
            val chat = session(store)
            chat.speak()
            post()
            assertEquals("failed", chat.row.delivery.phase)
            assertEquals(recordings.clips.last(), chat.row.voice)
            assertEquals(recordings.clips.last(), store.loadAll("alice", null).single().clip)
            chat.dismissFailed(chat.row.delivery.clientId)
            assertTrue(chat.state.value.outgoing.isEmpty())
            assertTrue(store.loadAll("alice", null).isEmpty())
            chat.close()
        }
    }

    @Test fun aRecordingThisDeviceCannotSaveStaysInMemoryAndSaysSo() = runBlocking {
        recordings.full = true
        val store = MemoryConversationOutboxStore()
        val left = session(store)
        val voice = recording()
        left.speak(voice)
        assertEquals(VoiceDelivery.UNSAVED, left.row.delivery.failureCode)
        assertTrue(left.row.delivery.canRetry)
        assertTrue(store.loadAll("alice", null).isEmpty())
        assertArrayEquals(audio, unsaved.audio(voice))
        left.close()

        val back = session(store)
        back.refresh()
        val id = back.row.delivery.clientId
        assertEquals("a switch and back keeps it", voice, back.row.recording)
        back.retry(id)
        assertEquals("the row still says so", VoiceDelivery.UNSAVED, back.row.delivery.failureCode)
        assertNothingPosted()
        recordings.full = false
        back.retry(id)
        assertEquals(id, json(post().body.readUtf8()).string("clientMessageId"))
        assertNull(unsaved.audio(voice))
        back.close()
    }

    @Test fun anOutboxThatCannotSaveLeavesNoFileAndDeleteForgetsTheRecording() = runBlocking {
        val memory = MemoryConversationOutboxStore()
        val full = object : ConversationOutboxStore by memory {
            override suspend fun save(entry: OutboxEntry) { throw IOException("No space left") }
        }
        val chat = session(full)
        val voice = recording()
        assertFalse(chat.keepVoice(voice, audio))
        assertEquals(VoiceDelivery.UNSAVED, chat.row.delivery.failureCode)
        assertFalse(recordings.file(voice).exists())
        chat.dismissFailed(chat.row.delivery.clientId)
        assertTrue(chat.state.value.outgoing.isEmpty())
        assertNull(unsaved.audio(voice))
        chat.refresh()
        assertTrue(chat.state.value.outgoing.isEmpty())
        chat.close()
    }

    @Test fun deletingAFailedRecordingRemovesItsFile() = runBlocking {
        recordings.broken = true
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        val voice = recording()
        chat.speak(voice)
        chat.dismissFailed(chat.row.delivery.clientId)
        assertTrue(chat.state.value.outgoing.isEmpty())
        assertTrue(store.loadAll("alice", null).isEmpty())
        assertFalse(recordings.file(voice).exists())
        chat.close()
    }

    @Test fun aRecordingOfAGroupThatClosedWaitsThereForRetry() = runBlocking {
        val store = MemoryConversationOutboxStore()
        val closed = session(store)
        closed.close()
        val voice = recording()
        assertFalse(closed.keepVoice(voice, audio, sends = false))
        val other = ConversationSession(client(), "bob", store = store, scope = scope, voices = recordings, unsavedVoices = unsaved)
        assertTrue(store.loadAll("bob", null).isEmpty())
        other.close()
        val back = session(store)
        back.refresh()
        assertEquals(VoiceDelivery.HELD, back.row.delivery.failureCode)
        assertFalse("it does not leave by itself", back.deliverQueued())
        assertNothingPosted()
        back.retry(back.row.delivery.clientId)
        assertEquals(recordings.clips.single().audio, json(post().body.readUtf8()).string("audio"))
        back.close()
    }

    @Test fun aSwitchDuringTheEncodingSendsNothing() = runBlocking {
        val encoding = CompletableDeferred<Unit>().also { recordings.encoding = it }
        val store = MemoryConversationOutboxStore()
        val chat = session(store)
        val voice = recording()
        val sending = scope.launch { chat.speak(voice) }
        until { chat.state.value.unsentMessages == 1 }
        chat.close()
        encoding.complete(Unit)
        sending.join()
        assertNothingPosted()
        assertEquals(voice, store.loadAll("alice", null).single().recording)
        assertTrue(recordings.file(voice).exists())
    }

    @Test fun oneMessageTooManyIsKeptButNotSent() = runBlocking {
        val store = MemoryConversationOutboxStore()
        repeat(UNSENT_MESSAGE_LIMIT) {
            val command = MessageCommand.create("Unsent $it")
            store.save(OutboxEntry(PendingMessage("alice", command), route = MainChatRoute.Members,
                delivery = OutgoingDelivery("alice/main", command.clientMessageId, command.text, phase = "failed", failureCode = "unconfirmed", retryable = true)))
        }
        val chat = session(store)
        val voice = recording()
        assertFalse(chat.keepVoice(voice, audio))
        assertEquals(VoiceDelivery.OVER_LIMIT, chat.state.value.outgoing.last().delivery.failureCode)
        assertEquals(voice, store.loadAll("alice", null).last().recording)
        assertTrue(recordings.file(voice).exists())
        chat.close()
    }

    @Test fun aRecordingThatIsGoneOffersNoRetry() = runBlocking {
        val chat = session(MemoryConversationOutboxStore())
        val voice = recording()
        assertTrue(chat.keepVoice(voice, audio))
        recordings.release(voice)
        chat.deliverQueued()
        assertEquals("local_upload_missing", chat.row.delivery.failureCode)
        assertFalse(chat.row.delivery.canRetry)
        assertNothingPosted()
        chat.close()
    }

    @Test fun deletingAnAccountRemovesTheMessagesOfItsGroups() = runBlocking {
        val store = FileConversationOutboxStore(directory)
        val keys = listOf("alice", "alice|owner:smiths", "alicia|owner:smiths")
        for (key in keys) store.save(OutboxEntry(PendingMessage(key, MessageCommand.create("Hello")), route = MainChatRoute.Members, clip = clip))
        store.deleteAccounts { it == "alice" || it.startsWith("alice|owner:") }
        assertEquals(listOf(0, 0, 1), keys.map { store.count(it) })
    }

    @Test fun aRecordingTakesTheAttachmentsOfItsHold() = runBlocking {
        val chat = session(MemoryConversationOutboxStore())
        chat.speak(attachmentIds = listOf("photo"), files = listOf(DeliveredFile("upload_photo", "Photo.jpg", "image/jpeg", 9)))
        val body = json(post().body.readUtf8())
        assertEquals(listOf("photo"), body.getValue("attachmentIds").jsonArray.map { it.jsonPrimitive.content })
        assertTrue(body.getValue("keepAudio").jsonPrimitive.boolean)
        assertEquals(listOf("upload_photo"), chat.row.files.map { it.fileId })
        chat.close()
    }

    @Test fun theLocalRowStaysUntilTheServerRowHasTheVoicePart() = runBlocking {
        val chat = session(MemoryConversationOutboxStore())
        chat.speak()
        val id = json(post().body.readUtf8()).string("clientMessageId")
        fun row(parts: String) = """{"id":"saved","clientMessageId":"$id","role":"user","sequence":1,"text":"See you at seven","status":"completed","parts":[$parts]}"""
        history = page(row(""))
        chat.refresh()
        assertEquals("the bubble keeps its audio", recordings.clips.single(), chat.row.voice)
        history = page(row(part()))
        chat.refresh()
        assertTrue(chat.state.value.outgoing.isEmpty())
        assertEquals("upload_clip", chat.state.value.messages.single().voiceNote?.fileId)
        assertEquals(1, chat.state.value.entries.size)
        chat.close()
    }
}
