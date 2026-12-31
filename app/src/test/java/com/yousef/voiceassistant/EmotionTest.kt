package com.yousef.voiceassistant

import com.yousef.voiceassistant.data.Emotion
import org.junit.Assert.assertEquals
import org.junit.Test

class EmotionTest {

    @Test
    fun parsesModelLabels() {
        assertEquals(Emotion.HAPPY, Emotion.from("happy"))
        assertEquals(Emotion.SAD, Emotion.from(" SAD "))
        assertEquals(Emotion.THINKING, Emotion.from("thinking"))
        assertEquals(Emotion.CALM, Emotion.from("whatever"))
        assertEquals(Emotion.CALM, Emotion.from(null))
    }

    @Test
    fun guessesFromArabicText() {
        assertEquals(Emotion.SAD, Emotion.guess("للأسف مش لاقي الحاجة دي"))
        assertEquals(Emotion.HAPPY, Emotion.guess("تمام، ده رائع"))
    }
}
