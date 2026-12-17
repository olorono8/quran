package com.example.qurancoach.ui

import android.Manifest
import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import com.example.qurancoach.align.Mode
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.qurancoach.align.WordResult
import com.example.qurancoach.align.WordStatus
import com.example.qurancoach.audio.AudioCapture
import com.example.qurancoach.data.AyahIndex
import com.example.qurancoach.data.Corpus
import com.example.qurancoach.data.CorpusLoader
import com.example.qurancoach.data.Surah
import com.example.qurancoach.engine.RecitationEngine
import com.example.qurancoach.model.PhonemeModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

class MainViewModel(private val app: Application) : AndroidViewModel(app) {
    @Volatile var corpus: Corpus? = null
        private set
    private var engine: RecitationEngine? = null

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()
    private val _ui = MutableStateFlow(RecitationEngine.UiState())
    val ui: StateFlow<RecitationEngine.UiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.Default) {
            val c = CorpusLoader.load(app)
            val e = RecitationEngine(c, AyahIndex(c.ayat), PhonemeModel(app))
            corpus = c
            engine = e
            _ready.value = true
            e.state.collect { _ui.value = it }
        }
    }

    /** surah == null -> auto-detect which ayah is being recited. */
    fun start(surah: Int?, startAyah: Int, mode: Mode) {
        val e = engine ?: return
        val c = corpus ?: return
        var startWord = 0
        if (surah != null) {
            val s = c.surahs[surah] ?: return
            startWord = s.ayahFirstWord[(startAyah - 1).coerceIn(0, s.ayahFirstWord.lastIndex)]
        }
        e.start(viewModelScope, AudioCapture().chunks(), surah, startWord, mode)
    }

    fun stop() { engine?.stop() }
    override fun onCleared() { engine?.stop() }
}

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { RecitationScreen(vm) } }
    }
}

private fun colorFor(s: WordStatus): Color = when (s) {
    WordStatus.OK -> Color(0x5534C759)
    WordStatus.REVIEW -> Color(0x66FFB300)
    WordStatus.WRONG, WordStatus.MISSED -> Color(0x66FF3B30)
    WordStatus.ACTIVE -> Color(0x552196F3)
    WordStatus.PENDING -> Color.Transparent
}

private fun ayahText(s: Surah, i: Int, results: List<WordResult>): AnnotatedString = buildAnnotatedString {
    val from = s.ayahFirstWord[i]
    val to = if (i + 1 < s.ayahFirstWord.size) s.ayahFirstWord[i + 1] else s.words.size
    for (w in from until to) {
        val st = results.getOrNull(w)?.status ?: WordStatus.PENDING
        withStyle(SpanStyle(background = colorFor(st))) { append(s.words[w].text) }
        append(" ")
    }
    append("\uFD3F${i + 1}\uFD3E")
}

@Composable
fun RecitationScreen(vm: MainViewModel) {
    val ready by vm.ready.collectAsState()
    val ui by vm.ui.collectAsState()
    var surahText by remember { mutableStateOf("1") }
    var ayahText by remember { mutableStateOf("1") }
    var mode by remember { mutableStateOf(Mode.TAJWEED) }
    var auto by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()
    val surah = vm.corpus?.surahs?.get(ui.surah)

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val n = surahText.toIntOrNull()
            if (auto) vm.start(null, 1, mode) else if (n != null && n in 1..114) vm.start(n, ayahText.toIntOrNull() ?: 1, mode)
        }
    }

    LaunchedEffect(ui.cursor, ui.surah) {
        if (surah != null && surah.words.isNotEmpty()) {
            val a = surah.ayahOfWord[ui.cursor.coerceIn(0, surah.words.lastIndex)] - 1
            listState.animateScrollToItem(a)
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((m, label) in listOf(Mode.TAJWEED to "Tajweed & Makharij", Mode.FAST to "Fast Recitation")) {
                if (m == mode) Button(onClick = {}) { Text(label) }
                else OutlinedButton(enabled = !ui.listening, onClick = { mode = m }) { Text(label) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Auto-detect")
            Switch(checked = auto, onCheckedChange = { auto = it })
            if (!auto) {
                OutlinedTextField(
                    value = surahText, onValueChange = { surahText = it },
                    label = { Text("Surah #") }, singleLine = true, modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = ayahText, onValueChange = { ayahText = it },
                    label = { Text("Ayah #") }, singleLine = true, modifier = Modifier.weight(1f),
                )
            }
            Button(
                enabled = ready,
                onClick = { if (ui.listening) vm.stop() else permission.launch(Manifest.permission.RECORD_AUDIO) },
            ) { Text(if (ui.listening) "Stop" else "Start") }
        }
        if (!ready) Text("Loading model…")
        if (ui.message.isNotEmpty()) Text(ui.message, style = MaterialTheme.typography.bodyMedium)

        // Quran text is RTL; bundle a proper Uthmani font (e.g. KFGQPC Hafs / Amiri Quran) for correct marks.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (surah != null && ui.results.isNotEmpty()) { // nothing to show until an ayah is detected
                    items(surah.ayahFirstWord.size) { i ->
                        Text(
                            ayahText(surah, i, ui.results),
                            style = TextStyle(fontSize = 26.sp, lineHeight = 48.sp),
                            modifier = Modifier.padding(vertical = 6.dp),
                        )
                    }
                }
            }
        }

        // Latest remarks near the cursor
        if (surah != null) {
            val from = max(0, ui.cursor - 40)
            val to = min(ui.cursor, ui.results.lastIndex)
            val flagged = if (to >= from) (from..to).filter { ui.results[it].remarks.isNotEmpty() }.takeLast(5) else emptyList()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (w in flagged) {
                    Text("${surah.words[w].text}: ${ui.results[w].remarks.joinToString("; ") { it.text }}",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text(
            "AI can be wrong. This is a study aid and does not replace a qualified teacher.",
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
