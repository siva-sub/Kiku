package com.kiku.app.security

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint
import com.kiku.pipeline.speaker.KnownSpeaker
import com.kiku.pipeline.speaker.SpeakerEvidence
import com.kiku.pipeline.speaker.SpeakerMatching
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

data class EnrolmentCounts(val segmentsStored: Int, val voiceprintsStored: Int)

data class DeletionCounts(
    val profilesDeleted: Int,
    val voiceprintsDeleted: Int,
    val segmentsDeleted: Int
)

/**
 * Encrypted voiceprints and their profiles (ADR-0021).
 *
 * Biometric data is stored only under [EncryptedFileStore]; the only read path is one profile at a
 * time for matching, and [all] for the whole-session batch matcher. There is deliberately no export,
 * share, or meeting-file path: a voiceprint is not a document. Deletion reports how many segments it
 * removed so the settings screen can state the truth.
 */
class VoiceprintStore(root: File, aead: Aead) {

    private val store = EncryptedFileStore(root, aead, "voiceprint")
    private val selection = EncryptedFileStore(File(root, "identity"), aead, "voice-owner")

    @Synchronized
    fun upsert(profile: SpeakerProfile, print: Voiceprint): EnrolmentCounts {
        writeProfile(profile, print)
        if (profile.isOwner) selection.write("current", profile.id.value.toByteArray(Charsets.UTF_8))
        return EnrolmentCounts(segmentsStored = print.segmentCount, voiceprintsStored = 1)
    }

    /**
     * Replace only an explicitly selected, still-existing profile. Preserve the encrypted owner selector
     * and all reader edits. A model change requires a fresh print, never a blend across embedding spaces.
     */
    @Synchronized
    fun replaceVoiceprint(print: Voiceprint) {
        val current = requireNotNull(load(print.speakerId)) { "This speaker profile no longer exists" }
        require(print.segmentCount >= SpeakerEvidence.MIN_SEGMENTS) { "Not enough voice samples" }
        if (print.modelId == current.print.modelId) {
            val similarity = SpeakerMatching.cosine(print.embedding, current.print.embedding)
            require(similarity >= SpeakerMatching.ABSOLUTE_FLOOR) {
                "The new voice does not match this profile. The original voiceprint was kept."
            }
        }
        writeProfile(current.profile.copy(enrolledSegments = print.segmentCount), print)
    }

    private fun writeProfile(profile: SpeakerProfile, print: Voiceprint) {
        require(profile.id == print.speakerId) { "profile and voiceprint must describe the same person" }
        require(print.segmentCount > 0) { "a voiceprint needs at least one enrolled segment" }
        require(print.embedding.size in 1..MAX_EMBEDDING && print.embedding.any { it != 0f }) {
            "a voiceprint needs a non-zero embedding"
        }
        require(print.modelId.isNotBlank() && print.spread.isFinite()) { "invalid voiceprint metadata" }
        require(print.embedding.all { it.isFinite() }) { "a voiceprint embedding must be finite" }
        require(profile.tags.size <= 32 && profile.tags.all { it.length <= 40 }) { "invalid speaker tags" }
        store.write(profile.id.value, encode(profile, print))
    }

    // DataInputStream reports truncation as IOException and bad fields as IllegalArgumentException.
    @Suppress("TooGenericExceptionCaught")
    @Synchronized
    fun load(id: SpeakerId): KnownSpeaker? {
        val bytes = store.read(id.value) ?: return null
        return try {
            val decoded = decode(bytes)
            require(decoded.person == id) { "voiceprint identity does not match its file" }
            decoded.copy(profile = decoded.profile.copy(isOwner = selectedOwner(rawProfiles()) == id))
        } catch (error: SecretIntegrityException) {
            throw error
        } catch (error: Exception) {
            throw SecretIntegrityException("voiceprint record is malformed", error)
        }
    }

    /** In-process matching input with one explicit owner, never the first profile in storage order. */
    @Synchronized
    fun all(): List<KnownSpeaker> {
        val profiles = rawProfiles()
        val owner = selectedOwner(profiles)
        return profiles.map { it.copy(profile = it.profile.copy(isOwner = it.person == owner)) }
    }

    /** One encrypted selector makes switching atomic without rewriting or retraining any voiceprint. */
    @Synchronized
    fun selectOwner(id: SpeakerId?) {
        if (id != null) {
            val person = load(id)
            require(person != null && person.profile.canBeIdentifiedByVoice && person.print.segmentCount >= 2) {
                "Choose an enrolled speaker with at least two voice segments"
            }
        }
        selection.write("current", id?.value.orEmpty().toByteArray(Charsets.UTF_8))
    }

    /** Profile edits leave every embedding, model id and enrolment timestamp untouched. */
    @Synchronized
    fun updateProfile(id: SpeakerId, name: String, tags: Set<String>) {
        val current = requireNotNull(load(id)) { "This speaker profile no longer exists" }
        val clean = name.trim()
        require(clean.isNotEmpty() && clean.length <= 120 && clean.none { it in "*:[]\r\n" }) {
            "Use a non-empty speaker name without transcript delimiters"
        }
        val cleanedTags = tags.map { it.trim() }.filter { it.isNotEmpty() }.toSortedSet()
        require(cleanedTags.size <= 32 && cleanedTags.all { it.length <= 40 && '\n' !in it && '\r' !in it }) {
            "Use at most 32 single-line tags of at most 40 characters"
        }
        val edited = current.profile.copy(displayName = clean, nameSource = NameSource.TYPED, tags = cleanedTags)
        upsert(edited, current.print)
    }

    private fun rawProfiles(): List<KnownSpeaker> = store.names().mapNotNull { name ->
        runCatching { store.read(name)?.let(::decode)?.takeIf { it.person.value == name } }.getOrNull()
    }

    private fun selectedOwner(profiles: List<KnownSpeaker>): SpeakerId? {
        val explicit = selection.read("current")
        if (explicit != null) {
            val id = explicit.toString(Charsets.UTF_8)
            return profiles.singleOrNull { it.person.value == id }?.person
        }
        // Legacy flags are honored only when unambiguous. Multiple owners never resolve by file order.
        return profiles.singleOrNull { it.profile.isOwner }?.person
    }

    @Synchronized
    fun delete(id: SpeakerId): DeletionCounts {
        val existing = runCatching { load(id) }.getOrNull()
        val removed = store.delete(id.value)
        return if (!removed) DeletionCounts(0, 0, 0) else DeletionCounts(
            profilesDeleted = 1,
            voiceprintsDeleted = 1,
            segmentsDeleted = existing?.print?.segmentCount ?: 0
        )
    }

    @Synchronized
    fun deleteAll(): DeletionCounts {
        val counts = store.names().map { name -> delete(SpeakerId(name)) }
        return DeletionCounts(
            profilesDeleted = counts.sumOf { it.profilesDeleted },
            voiceprintsDeleted = counts.sumOf { it.voiceprintsDeleted },
            segmentsDeleted = counts.sumOf { it.segmentsDeleted }
        )
    }

    private fun encode(profile: SpeakerProfile, print: Voiceprint): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeInt(MAGIC)
            data.writeInt(VERSION)
            data.writeUTF(profile.id.value)
            data.writeUTF(profile.displayName)
            data.writeUTF(profile.nameSource.name)
            data.writeBoolean(profile.contactId != null)
            profile.contactId?.let(data::writeLong)
            data.writeInt(profile.enrolledSegments)
            data.writeLong(profile.createdAtMs)
            data.writeUTF(print.modelId)
            data.writeDouble(print.spread)
            data.writeInt(print.segmentCount)
            data.writeLong(print.updatedAtMs)
            data.writeInt(print.embedding.size)
            print.embedding.forEach(data::writeFloat)
            // Version 2 appends owner status; version 1 records read as non-owner, never as a guess.
            data.writeBoolean(profile.isOwner)
            data.writeInt(profile.tags.size)
            profile.tags.sorted().forEach(data::writeUTF)
        }
        return out.toByteArray()
    }

    private fun decode(bytes: ByteArray): KnownSpeaker {
        DataInputStream(ByteArrayInputStream(bytes)).use { data ->
            require(data.readInt() == MAGIC) { "not a Kiku voiceprint" }
            val version = data.readInt()
            require(version in 1..VERSION) { "unsupported voiceprint version" }
            val id = SpeakerId(data.readUTF())
            val name = data.readUTF()
            val source = runCatching { NameSource.valueOf(data.readUTF()) }.getOrElse {
                throw SecretIntegrityException("unknown name source in voiceprint")
            }
            val contactId = if (data.readBoolean()) data.readLong() else null
            val enrolled = data.readInt()
            val createdAt = data.readLong()
            val modelId = data.readUTF()
            val spread = data.readDouble()
            val segments = data.readInt()
            val updatedAt = data.readLong()
            val size = data.readInt()
            require(size in 1..MAX_EMBEDDING) { "voiceprint embedding size is invalid" }
            val embedding = FloatArray(size) { data.readFloat() }
            val isOwner = version >= 2 && data.readBoolean()
            val tagCount = if (version >= 3) data.readInt() else 0
            require(tagCount in 0..32) { "invalid profile tag count" }
            val tags = (0 until tagCount).map { data.readUTF() }.toSet()
            require(tags.all { it.length <= 40 }) { "invalid profile tag length" }
            val profile = SpeakerProfile(id, name, source, contactId, enrolled, createdAt, isOwner, tags)
            val print = Voiceprint(id, embedding, spread, segments, modelId, updatedAt)
            return KnownSpeaker(profile, print)
        }
    }

    private companion object {
        const val MAGIC = 0x4B5650 // "KVP"
        const val VERSION = 3
        const val MAX_EMBEDDING = 8_192
    }
}
