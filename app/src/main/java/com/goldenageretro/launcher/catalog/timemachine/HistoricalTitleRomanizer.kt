/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import java.text.Normalizer

/**
 * Normalizes non-Latin historical archive titles into readable English / Romanized script for
 * display in the Year in Review newspaper and Discover lists without fabricating translations:
 *
 * 1. Latin-script titles pass through unchanged.
 * 2. When a title contains Japanese/Chinese/Korean script and the archive record carries a
 *    source-attested English or Romanized (`ja-latn`) alias, returns that verified alias.
 * 3. When a title contains Japanese Kana (Hiragana/Katakana) with no Kanji/Hanzi and no Latin
 *    alias, applies deterministic Modified Hepburn phonetic transliteration.
 * 4. Otherwise returns the original title verbatim so no unverified translation is ever invented.
 */
internal fun readableHistoricalTitle(title: String, aliases: List<String> = emptyList()): String {
    val clean = title.trim()
    if (clean.isEmpty() || !containsNonLatinCjk(clean)) return clean
    val attestedLatin = aliases.firstOrNull { alias ->
        val a = alias.trim()
        a.length >= 2 && !containsNonLatinCjk(a) && a.any { it in 'A'..'Z' || it in 'a'..'z' }
    }?.trim()
    if (attestedLatin != null) return attestedLatin
    if (!containsIdeographOrHangul(clean) && containsKana(clean)) {
        val romanized = kanaToRomaji(clean)
        if (romanized.isNotBlank()) return romanized
    }
    return clean
}

internal fun containsNonLatinCjk(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        if (isNonLatinCjkCodePoint(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

private fun isNonLatinCjkCodePoint(cp: Int): Boolean =
    cp == 0x3005 || // CJK Ideographic Iteration Mark '々'
        cp == 0x3007 || // CJK Ideographic Number Zero '〇'
        cp in 0x1100..0x11FF || // Hangul Jamo
        cp in 0x3040..0x30FF || // Hiragana & Katakana
        cp in 0x3100..0x312F || // Bopomofo
        cp in 0x3130..0x318F || // Hangul Compatibility Jamo
        cp in 0x31F0..0x31FF || // Katakana Phonetic Extensions
        cp in 0x3400..0x4DBF || // CJK Unified Ideographs Extension A
        cp in 0x4E00..0x9FFF || // CJK Unified Ideographs
        cp in 0xA960..0xA97F || // Hangul Jamo Extended-A
        cp in 0xAC00..0xD7FF || // Hangul Syllables & Extended-B
        cp in 0xF900..0xFAFF || // CJK Compatibility Ideographs
        cp in 0xFF65..0xFF9F || // Halfwidth Katakana
        cp in 0x20000..0x3FFFF // CJK Unified Ideographs Extensions B–I & Compatibility Supplement

/** True when [text] is non-blank and contains zero Japanese/Chinese/Korean script characters. */
internal fun isReadableEnglishDisplay(text: String): Boolean = text.isNotBlank() && !containsNonLatinCjk(text)

private val YEN_NUMBER_RE = Regex("""[¥￥]?\s*(\d[\d,]*)\s*円?""")
private val JP_CORP_SUFFIX_RE = Regex("""^(?:株式会社|有限会社|合同会社)\s*|\s*(?:株式会社|有限会社|合同会社)$""")

/**
 * Formats verified historical Yen / Japanese price tags into clean English display without inventing figures:
 * e.g. `¥5040円(税込)` -> `¥5,040 (tax incl.)`, `¥5900円(税抜)` -> `¥5,900 (pre-tax)`.
 */
internal fun readableHistoricalPrice(raw: String): String {
    val clean = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
    if (clean.isEmpty() || !containsNonLatinCjk(clean)) return clean
    if (clean.contains("オープン価格")) return "Open price"
    val m = YEN_NUMBER_RE.find(clean) ?: return clean
    val digits = m.groupValues[1].replace(",", "").toLongOrNull() ?: return clean
    val formatted = "¥%,d".format(java.util.Locale.US, digits)
    val taxSuffix = when {
        clean.contains("税込") -> " (tax incl.)"
        clean.contains("税抜") || clean.contains("税別") -> " (pre-tax)"
        else -> ""
    }
    return formatted + taxSuffix
}

/**
 * Maps verified official Japanese game/magazine publisher names to their recognized English corporate names,
 * or Hepburn-romanizes pure-Kana names. Returns `null` when [omitUnmappedKanji] is true and a Kanji-only
 * publisher has no verified English corporate mapping (never fabricating a translation).
 */
internal fun readableHistoricalPublisher(raw: String, omitUnmappedKanji: Boolean = false): String? {
    val clean = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
    if (clean.isEmpty()) return null
    if (!containsNonLatinCjk(clean)) return clean
    val stripped = clean.replace(JP_CORP_SUFFIX_RE, "").trim()
    KNOWN_JP_PUBLISHERS[clean]?.let { return it }
    KNOWN_JP_PUBLISHERS[stripped]?.let { return it }
    if (!containsIdeographOrHangul(stripped) && containsKana(stripped)) {
        val romaji = kanaToRomaji(stripped)
        if (romaji.isNotBlank()) return romaji
    }
    return if (omitUnmappedKanji) null else clean
}

private val KNOWN_JP_PUBLISHERS = mapOf(
    "任天堂" to "Nintendo",
    "バンダイナムコゲームス" to "Bandai Namco Games",
    "バンダイナムコエンターテインメント" to "Bandai Namco Entertainment",
    "カプコン" to "Capcom",
    "エレクトロニック・アーツ" to "Electronic Arts",
    "ソニー・コンピュータエンタテインメント" to "Sony Computer Entertainment",
    "ソニー・インタラクティブエンタテインメント" to "Sony Interactive Entertainment",
    "スクウェア・エニックス" to "Square Enix",
    "スクウェア" to "Square",
    "エニックス" to "Enix",
    "アイディアファクトリー" to "Idea Factory",
    "セガ" to "Sega",
    "セガ・エンタープライゼス" to "Sega Enterprises",
    "セガゲームス" to "Sega Games",
    "アスキー" to "ASCII",
    "ディースリー・パブリッシャー" to "D3 Publisher",
    "徳間書店" to "Tokuma Shoten",
    "徳間コミュニケーションズ" to "Tokuma Communications",
    "コーエー" to "Koei",
    "光栄" to "Koei",
    "コーエーテクモゲームス" to "Koei Tecmo",
    "コナミ" to "Konami",
    "コナミデジタルエンタテインメント" to "Konami",
    "ハドソン" to "Hudson Soft",
    "バンダイ" to "Bandai",
    "ナムコ" to "Namco",
    "アークシステムワークス" to "Arc System Works",
    "電波新聞社" to "Dempa Shimbunsha",
    "新声社" to "Shinseisha",
    "サクセス" to "Success",
    "ユービーアイソフト" to "Ubisoft",
    "日本マイクロソフト" to "Microsoft Japan",
    "サン電子" to "Sunsoft",
    "サンソフト" to "Sunsoft",
    "ソフエル" to "Sofel",
    "サイバーフロント" to "CyberFront",
    "イマジニア" to "Imagineer",
    "タイトー" to "Taito",
    "双葉社" to "Futabasha",
    "エス・エヌ・ケイ" to "SNK",
    "SNKプレイモア" to "SNK Playmore",
    "MAGES." to "MAGES.",
    "システムソフト" to "SystemSoft",
    "システムソフト・アルファー" to "SystemSoft Alpha",
    "バンプレスト" to "Banpresto",
    "小学館" to "Shogakukan",
    "日本一ソフトウェア" to "Nippon Ichi Software",
    "勁文社" to "Keibunsha",
    "ハムスター" to "Hamster",
    "角川ゲームス" to "Kadokawa Games",
    "角川書店" to "Kadokawa Shoten",
    "タカラ" to "Takara",
    "タカラトミー" to "Takara Tomy",
    "工学社" to "Kogakusha",
    "テクモ" to "Tecmo",
    "スパイク" to "Spike",
    "スパイク・チュンソフト" to "Spike Chunsoft",
    "マーベラスエンターテイメント" to "Marvelous Entertainment",
    "マーベラス" to "Marvelous",
    "日本テレネット" to "Telenet Japan",
    "日本ファルコム" to "Nihon Falcom",
    "マイクロキャビン" to "Micro Cabin",
    "キッド" to "KID",
    "ヒューマン" to "Human Entertainment",
    "ティーアンドイーソフト" to "T&E Soft",
    "エム・ティー・オー" to "MTO",
    "コンパイルハート" to "Compile Heart",
    "コンパイル" to "Compile",
    "アイイーインスティテュート" to "IE Institute",
    "PIACCI" to "PIACCI",
    "アスガルド" to "Asgard",
    "ジェーアイシーシー出版局" to "JICC Publishing",
    "アートムーヴ" to "Art Move",
    "エンターグラム" to "Entergram",
    "加賀クリエイト" to "Kaga Create",
    "メディアファイブ" to "Media5",
    "ブロッコリー" to "Broccoli",
    "テイクツー・インタラクティブ・ジャパン" to "Take-Two Interactive Japan",
    "カルチャーブレーン" to "Culture Brain",
    "スターフィッシュ・エスディ" to "Starfish-SD",
    "テクノソフト" to "Tecnosoft",
    "オークス" to "Oaks",
    "ビクター音楽産業" to "Victor Musical Industries",
    "ビクターインタラクティブソフトウェア" to "Victor Interactive Software",
    "プロトタイプ" to "Prototype",
    "ジャレコ" to "Jaleco",
    "アートディンク" to "Artdink",
    "毎日コミュニケーションズ" to "Mainichi Communications",
    "トミー" to "Tomy",
    "フリュー" to "FuRyu",
    "講談社" to "Kodansha",
    "フロム・ソフトウェア" to "FromSoftware",
    "フライハイワークス" to "Flyhigh Works",
    "デービーソフト" to "dB-SOFT",
    "サミー" to "Sammy",
    "ウルフチーム" to "Wolf Team",
    "アトラス" to "Atlus",
    "アイレム" to "Irem",
    "データイースト" to "Data East",
    "データ・イースト" to "Data East",
    "ケムコ" to "Kemco",
    "ナツメ" to "Natsume",
    "ポニーキャニオン" to "Pony Canyon",
    "バップ" to "VAP",
    "ユークス" to "Yuke's",
    "東宝" to "Toho",
    "東芝EMI" to "Toshiba EMI",
    "キングレコード" to "King Records",
    "アルトロン" to "Altron",
    "チュンソフト" to "Chunsoft",
    "レベルファイブ" to "Level-5",
    "エンターブレイン" to "Enterbrain",
    "集英社" to "Shueisha",
)

private fun containsKana(text: String): Boolean = text.any { ch ->
    ch in '\u3041'..'\u3096' || ch in '\u30A1'..'\u30FA' || ch in '\uFF65'..'\uFF9F'
}

private fun containsIdeographOrHangul(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        if (isIdeographOrHangulCodePoint(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

private fun isIdeographOrHangulCodePoint(cp: Int): Boolean =
    cp == 0x3005 || cp == 0x3007 ||
        cp in 0x1100..0x11FF || cp in 0x3100..0x318F ||
        cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF ||
        cp in 0xA960..0xA97F || cp in 0xAC00..0xD7FF ||
        cp in 0xF900..0xFAFF || cp in 0x20000..0x3FFFF

/** Deterministic Modified Hepburn phonetic transliteration for pure Kana + ASCII titles. */
internal fun kanaToRomaji(raw: String): String {
    val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
    val hira = buildString(normalized.length) {
        for (ch in normalized) {
            append(
                when {
                    ch in '\u30A1'..'\u30F6' -> (ch.code - 0x60).toChar()
                    ch == '\u30FB' -> ' ' // Katakana middle dot -> word separator
                    ch == '\u3000' -> ' '
                    else -> ch
                },
            )
        }
    }
    val out = StringBuilder(hira.length * 2)
    var i = 0
    while (i < hira.length) {
        val ch = hira[i]
        if (ch == 'っ' && i + 1 < hira.length) {
            val next = lookupDigraph(hira, i + 1) ?: lookupSingleKana(hira[i + 1])
            if (!next.isNullOrEmpty() && next[0] in 'a'..'z') {
                out.append(if (next.startsWith("ch")) 't' else next[0])
                i++
                continue
            }
        }
        if (ch == 'ー') {
            i++
            continue
        }
        val dig = if (i + 1 < hira.length) lookupDigraph(hira, i) else null
        if (dig != null) {
            out.append(dig)
            i += 2
            continue
        }
        val single = lookupSingleKana(ch)
        if (single != null) {
            out.append(single)
            i++
            continue
        }
        out.append(ch)
        i++
    }
    return out.toString()
        .replace(Regex("\\s+"), " ")
        .trim()
        .split(' ')
        .joinToString(" ") { word ->
            if (word.isEmpty() || word.any { it in 'A'..'Z' }) {
                word
            } else {
                word.replaceFirstChar { it.uppercaseChar() }
            }
        }
}

private fun lookupDigraph(s: String, idx: Int): String? {
    if (idx + 1 >= s.length) return null
    return KANA_DIGRAPHS[s.substring(idx, idx + 2)]
}

private fun lookupSingleKana(ch: Char): String? = KANA_SINGLES[ch]

private val KANA_DIGRAPHS = mapOf(
    "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
    "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho", "しぇ" to "she",
    "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho", "ちぇ" to "che",
    "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
    "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
    "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
    "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
    "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
    "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo", "じぇ" to "je",
    "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
    "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
    "ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo",
    "てぃ" to "ti", "でぃ" to "di", "とぅ" to "tu", "どぅ" to "du",
    "うぃ" to "wi", "うぇ" to "we", "うぉ" to "wo",
    "ゔぁ" to "va", "ゔぃ" to "vi", "ゔぇ" to "ve", "ゔぉ" to "vo",
    "つぁ" to "tsa", "つぃ" to "tsi", "つぇ" to "tse", "つぉ" to "tso",
)

private val KANA_SINGLES = mapOf(
    'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
    'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o",
    'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
    'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
    'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
    'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
    'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
    'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
    'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
    'ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo",
    'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
    'わ' to "wa", 'ゐ' to "wi", 'ゑ' to "we", 'を' to "o", 'ん' to "n",
    'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
    'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
    'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
    'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
    'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po",
    'ゔ' to "vu",
)
