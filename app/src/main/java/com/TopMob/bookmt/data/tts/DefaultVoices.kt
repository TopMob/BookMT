package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.*

object DefaultVoices {
    // Upstream generate_voices_bin.py sorts F1..F5,M1..M5: F1=0, F2=1, M1=5, M2=6.
    val female = VoiceProfile("supertonic-f1", "Female · F1", "tts/supertonic-3",
        "tts/supertonic-3/unicode_indexer.bin", sampleRate = 44100, speakerId = 0,
        suitableRoles = setOf(SpeakerRole.NARRATOR, SpeakerRole.FEMALE_CHARACTER))
    val femaleDialogue = female.copy(id = "supertonic-f2", displayName = "Female · F2", speakerId = 1,
        suitableRoles = setOf(SpeakerRole.FEMALE_CHARACTER))
    val male = female.copy(id = "supertonic-m1", displayName = "Male · M1", speakerId = 5,
        suitableRoles = setOf(SpeakerRole.NARRATOR, SpeakerRole.MALE_CHARACTER))
    val maleDialogue = female.copy(id = "supertonic-m2", displayName = "Male · M2", speakerId = 6,
        suitableRoles = setOf(SpeakerRole.MALE_CHARACTER))
    val narrator = female
    val assignment = VoiceAssignment(narrator)

    fun forSettings(settings: ReaderSettings): VoiceAssignment {
        val speed = settings.sanitized().ttsSpeed
        val narratorVoice = (if (settings.ttsMaleVoice) male else female).copy(speed = speed)
        if (!settings.ttsMultiVoice) return VoiceAssignment(narratorVoice)
        val femaleVoice = (if (settings.ttsMaleVoice) female else femaleDialogue).copy(speed = speed)
        val maleVoice = (if (settings.ttsMaleVoice) maleDialogue else male).copy(speed = speed)
        return VoiceAssignment(
            narrator = narratorVoice,
            maleCharacter = maleVoice,
            femaleCharacter = femaleVoice,
            unknownCharacter = null,
        )
    }

    fun name(id: String, context: android.content.Context? = null): String {
        if (context != null) {
            if (id == female.id || id == femaleDialogue.id) return context.getString(com.TopMob.bookmt.R.string.voice_female)
            if (id == male.id || id == maleDialogue.id) return context.getString(com.TopMob.bookmt.R.string.voice_male)
        }
        return listOf(female, femaleDialogue, male, maleDialogue).firstOrNull { it.id == id }?.displayName ?: id
    }
}
