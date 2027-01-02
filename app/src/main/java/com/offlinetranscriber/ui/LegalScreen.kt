package com.offlinetranscriber.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Who made VoxNote, and what it contains that others made. Shared with the Mac version. */
object Legal {
    const val OWNER = "Onur Ozkan"
    const val COPYRIGHT = "Copyright © 2026–2027 $OWNER. All rights reserved."

    /** [text]: names of files in resources/legal. */
    class Part(val name: String, val use: String, val credit: String, val licence: String, val url: String, vararg val text: String)

    private val common = listOf(
        Part("TinyASR", "Live speech recognition: program and language models. Changed for VoxNote: more keywords, passed on exactly as typed.",
            "By the TinyASR authors (dkaraush, Telegram). Models trained mainly on YODAS v3 by ESPnet (CC BY 3.0).", "Apache License 2.0", "https://github.com/dkaraush/tinyasr", "apache-2.0"),
        Part("CAM++ (3D-Speaker)", "Tells voices apart.", "By the 3D-Speaker authors (ModelScope, Alibaba). ONNX file from sherpa-onnx (k2-fsa).", "Apache License 2.0", "https://github.com/modelscope/3D-Speaker", "apache-2.0"),
        Part("YAMNet", "Names sounds such as music or a doorbell.", "Copyright Google LLC and the TensorFlow authors.", "Apache License 2.0", "https://github.com/tensorflow/models/tree/master/research/audioset/yamnet", "apache-2.0"),
        Part("Silero VAD", "Detects speech and silence.", "Copyright (c) 2020-present Silero Team", "MIT License", "https://github.com/snakers4/silero-vad", "mit"),
        Part("pyannote segmentation 3.0", "Hears who speaks when, and when people speak at once.", "Copyright (c) 2022 CNRS. By Hervé Bredin and others (pyannote.audio). ONNX file from sherpa-onnx (k2-fsa).", "MIT License", "https://huggingface.co/pyannote/segmentation-3.0", "mit"),
        Part("ONNX Runtime", "Runs the models for voices and sounds.", "Copyright (c) Microsoft Corporation. Notices for the software inside it: ThirdPartyNotices.txt at the address below.", "MIT License", "https://github.com/microsoft/onnxruntime", "mit"),
        Part("Word lists: wordfreq", "Ordinary words, so that they are not taken for misspelt keywords. Selected and sorted for VoxNote; the lists stay under this licence.",
            "wordfreq, copyright 2022 Robyn Speer. Contains data from SUBTLEX (Marc Brysbaert et al., freely available), OpenSubtitles (opensubtitles.org), Google Books Ngrams (books.google.com/ngrams), " +
                "Wikipedia, ParaCrawl and the Leeds Internet Corpus.",
            "Creative Commons Attribution-ShareAlike 4.0 (data), Apache License 2.0 (program)", "https://creativecommons.org/licenses/by-sa/4.0/\nhttps://github.com/rspeer/wordfreq", "apache-2.0"),
        Part("Word lists: Hunspell dictionaries", "Used to select the words in the lists. The dictionaries themselves are not in the app.",
            "English: copyright 2000-2018 Kevin Atkinson (MIT and BSD). Dutch: copyright (c) 2020 OpenTaal (BSD 3-Clause or CC BY 3.0). French: Olivier R., Grammalecte (MPL 2.0). " +
                "Turkish: copyright (c) 2014 Harun Reşit Zafer (MIT). Spanish: Santiago Bosio and others (used under MPL 1.1).",
            "A licence for each language, named above", "https://github.com/wooorm/dictionaries", "mit", "bsd-3-clause"),
        Part("Word lists: german-wordlist", "Used to select the German words.", "By Markus Enzenberger and contributors, given to the public domain.", "CC0 1.0 Universal", "https://github.com/enz/german-wordlist"),
        Part("Kotlin and AndroidX", "The programming language and the parts that screens and storage are made of.", "Copyright JetBrains s.r.o. and contributors; copyright The Android Open Source Project; copyright The Guava Authors.",
            "Apache License 2.0", "https://kotlinlang.org\nhttps://developer.android.com/jetpack/androidx", "apache-2.0"),
    )
    val phone = common + listOf(
        Part("whisper.cpp and ggml", "Optional engine for models you import.", "Copyright (c) 2023-2026 The ggml authors", "MIT License", "https://github.com/ggml-org/whisper.cpp", "mit"),
        Part("transcribe.cpp", "Optional engine for models you import.", "Copyright (c) 2026 The transcribe.cpp authors", "MIT License", "https://github.com/handy-computer/transcribe.cpp", "mit"),
        Part("miniz", "Unpacks data, inside transcribe.cpp.", "Copyright 2013-2014 RAD Game Tools and Valve Software\nCopyright 2010-2014 Rich Geldreich and Tenacious Software LLC", "MIT License", "https://github.com/richgel999/miniz", "mit"),
    )
    val mac = common + listOf(
        Part("Compose Multiplatform and Skiko", "Draw the windows.", "Copyright JetBrains s.r.o. and contributors", "Apache License 2.0", "https://github.com/JetBrains/compose-multiplatform", "apache-2.0"),
        Part("Skia", "Draws text and shapes.", "Copyright (c) 2011 Google Inc. All rights reserved.", "BSD 3-Clause License", "https://skia.org", "bsd-3-clause"),
        Part("OpenJDK", "The Java runtime inside the app.", "Copyright Oracle and/or its affiliates and the OpenJDK contributors. Its licence files are inside the app, under Contents/runtime/Contents/Home/legal.",
            "GNU General Public License 2.0 with the Classpath Exception", "https://openjdk.org/legal/gplv2+ce.html"),
        Part("SQLite and JSON-java", "Store texts and read settings files.", "Placed in the public domain by their authors.", "Public domain", "https://sqlite.org/copyright.html\nhttps://github.com/stleary/JSON-java"),
    )

    fun read(name: String): String = Legal::class.java.getResourceAsStream("/legal/$name.txt")!!.bufferedReader().use { it.readText().trim() }

    /** A licence with each paragraph on one line, so that it fits every width. */
    fun licence(name: String): String = read(name).split(Regex("\\n\\s*\\n")).joinToString("\n\n") { it.trim().replace(Regex("\\s*\\n\\s*"), " ") }
}

/** The last card of Settings. */
@Composable
fun AboutCard(version: String, engines: String) {
    val app = LocalApp.current
    SectionCard("About VoxNote") {
        Column {
            Text("Version $version", style = MaterialTheme.typography.bodyLarge)
            Text(engines, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column {
            Text("Developer and owner", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(Legal.OWNER, style = MaterialTheme.typography.bodyLarge)
        }
        Text(Legal.COPYRIGHT, style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = { app.go("legal") }) { Text("Copyright and licences") }
    }
}

/** The full notice, then everything in the app that others made, each with its licence. */
@Composable
fun LegalScreen(parts: List<Legal.Part>) {
    Column(Modifier.fillMaxSize()) {
        AppTopBar("Copyright and licences", showBack = true)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard {
                val notice = remember { Legal.read("notice").split("\n\n") }
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val (name, copyright) = notice[0].split("\n")
                        Column {
                            Text(name, style = MaterialTheme.typography.titleLarge)
                            Text(copyright, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        }
                        notice.drop(1).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            SectionCard("Made by others") {
                parts.forEachIndexed { i, p -> if (i > 0) HorizontalDivider(); PartRow(p) }
            }
        }
    }
}

@Composable
private fun PartRow(p: Legal.Part) {
    var open by rememberSaveable(p.name) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Hide the licence" else "Show the licence") { open = !open }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.bodyLarge)
                Text(p.licence, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
        }
        if (open) SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(p.use, style = MaterialTheme.typography.bodyMedium)
                Text(p.credit, style = MaterialTheme.typography.bodyMedium)
                Text(p.url, style = MaterialTheme.typography.bodySmall)
                p.text.forEach { f -> Text(remember(f) { Legal.licence(f) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}
