package com.wangzan101.mika.voice.cascade

import android.content.ContextWrapper
import com.wangzan101.mika.voice.model.MemoryVoiceCatalogBackend
import com.wangzan101.mika.voice.model.SttSelection
import com.wangzan101.mika.voice.model.VoiceCatalogStore
import com.wangzan101.mika.voice.model.adapters.testPackEntry
import com.wangzan101.mika.voice.model.voiceTestEnvironment
import com.wangzan101.mika.voice.ondevice.OnDeviceCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CascadeEngineListenTest {
    @Test fun onlyMikaCallsListenWithOnDevice() {
        val catalog = VoiceCatalogStore(MemoryVoiceCatalogBackend(), migrated = true)
        catalog.installVoicePack(testPackEntry("sense"))
        val pack = OnDeviceCatalog.ref("sense")
        catalog.setSttSelection(SttSelection.Model(pack))
        catalog.setPhoneVoice(engine = null, stt = pack, tts = null, ttsVoice = "")
        val engine = CascadeEngine(ContextWrapper(null), voiceTestEnvironment(catalog))

        // Mika Plus: разговор с Mika слушает выбранным пакетом (Whisper); настоящие звонки — по-прежнему нет
        assertEquals(pack, engine.listenRef(CallUse.InApp))
        assertNull(engine.listenRef(CallUse.Phone))
        assertEquals(StandardBlocker.NoListenModel, engine.blocker(CallUse.Phone))
    }
}
