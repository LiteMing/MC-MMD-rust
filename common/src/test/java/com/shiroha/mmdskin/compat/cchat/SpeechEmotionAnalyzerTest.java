package com.shiroha.mmdskin.compat.cchat;

import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.MoodResult;
import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.SpeechMood;
import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.VowelTarget;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpeechEmotionAnalyzerTest {

    @Test
    void detectsChineseJapaneseAndEnglishMoods() {
        MoodResult happyZh = SpeechEmotionAnalyzer.analyzeMood("太好了！谢谢你，今天真开心~");
        assertEquals(SpeechMood.HAPPY, happyZh.mood());
        assertTrue(happyZh.intensity() > 0.3f);

        MoodResult shyZh = SpeechEmotionAnalyzer.analyzeMood("哎呀，讨厌啦，有点害羞……");
        assertEquals(SpeechMood.SHY, shyZh.mood());

        MoodResult angryEn = SpeechEmotionAnalyzer.analyzeMood("Stop! That makes me really angry!!");
        assertEquals(SpeechMood.ANGRY, angryEn.mood());

        MoodResult sadJa = SpeechEmotionAnalyzer.analyzeMood("ごめんね、少し悲しいな……");
        assertEquals(SpeechMood.SAD, sadJa.mood());

        MoodResult surprised = SpeechEmotionAnalyzer.analyzeMood("えっ！？真的吗！？");
        assertEquals(SpeechMood.SURPRISED, surprised.mood());

        MoodResult curious = SpeechEmotionAnalyzer.analyzeMood("这是什么地方？为什么会这样呢？");
        assertEquals(SpeechMood.CURIOUS, curious.mood());

        MoodResult neutral = SpeechEmotionAnalyzer.analyzeMood("今天天气不错。");
        assertEquals(SpeechMood.NEUTRAL, neutral.mood());
    }

    @Test
    void pausesOnPunctuationAndStageDirections() {
        assertTrue(SpeechEmotionAnalyzer.vowelForGlyph("你好，世界", 3).pause());
        assertTrue(SpeechEmotionAnalyzer.vowelForGlyph("hello world", 6).pause());

        // Inside *action* or （动作描写） the character is acting, not speaking aloud
        String stageEn = "*smiles softly* Hello!";
        assertTrue(SpeechEmotionAnalyzer.vowelForGlyph(stageEn, 5).pause());
        assertFalse(SpeechEmotionAnalyzer.vowelForGlyph(stageEn, 18).pause());

        String stageZh = "（微微歪头）你好呀！";
        assertTrue(SpeechEmotionAnalyzer.vowelForGlyph(stageZh, 4).pause());
        assertFalse(SpeechEmotionAnalyzer.vowelForGlyph(stageZh, 8).pause());
    }

    @Test
    void mapsJapaneseKanaAndLatinVowelsAccurately() {
        VowelTarget ka = SpeechEmotionAnalyzer.vowelForGlyph("かきくけこ", 1);
        assertFalse(ka.pause());
        assertTrue(ka.a() > ka.i() && ka.a() > ka.u());

        VowelTarget ki = SpeechEmotionAnalyzer.vowelForGlyph("かきくけこ", 2);
        assertTrue(ki.i() > ki.a());

        VowelTarget ku = SpeechEmotionAnalyzer.vowelForGlyph("かきくけこ", 3);
        assertTrue(ku.u() > ki.u());

        VowelTarget ke = SpeechEmotionAnalyzer.vowelForGlyph("かきくけこ", 4);
        assertTrue(ke.e() > ke.a());

        VowelTarget ko = SpeechEmotionAnalyzer.vowelForGlyph("かきくけこ", 5);
        assertTrue(ko.o() > ko.a());

        VowelTarget oEn = SpeechEmotionAnalyzer.vowelForGlyph("oh", 1);
        assertTrue(oEn.o() > oEn.a());
    }
}
