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
 * English display labels only. Never feed translated text into matching, date selection or launch.
 * Use whole names so a sequel, bonus disc or regional variant cannot inherit the base game's name.
 */
internal fun historicalGameTitle(title: String, aliases: List<String> = emptyList()): String {
    if (!containsNonLatinCjk(title)) return title.trim()
    val label = Normalizer.normalize(title, Normalizer.Form.NFKC).trim()
    val suffix = editionLabels.keys.firstOrNull { label.endsWith(it) }
    val base = if (suffix == null) {
        label
    } else {
        label.removeSuffix(suffix).trimEnd().trimEnd(';', ':', '-', '—', '–', '/').trimEnd()
    }
    val english = englishTitles[base]
    if (english != null) return if (suffix == null) english else "$english — " + editionLabels.getValue(suffix)
    if (suffix != null && isReadableEnglishDisplay(base)) return "$base — " + editionLabels.getValue(suffix)
    return readableHistoricalTitle(title, aliases)
}

private val editionLabels = mapOf(
    "ダウンロード版" to "Download Edition",
    "パッケージ版" to "Physical Edition",
    "初回限定特装版" to "Limited First Print Special Edition",
    "初回限定版" to "Limited First Print Edition",
    "初回版" to "First Print Edition",
    "特典同梱限定版" to "Limited Edition with Bonus",
    "限定版" to "Limited Edition",
    "通常版" to "Standard Edition",
    "廉価版" to "Budget Edition",
    "日本語版" to "Japanese Edition",
)

private val englishTitles = mapOf(
    "NEWラブプラス" to "New LovePlus",
    "NEWラブプラス+" to "New LovePlus+",
    "ラブプラス" to "LovePlus",
    "ラブプラス+" to "LovePlus+",
    "ゼルダの伝説" to "The Legend of Zelda",
    "ゼルダの伝説1" to "The Legend of Zelda 1",
    "ゼルダの伝説 1" to "The Legend of Zelda 1",
    "ゼルダの伝説 神々のトライフォース" to "The Legend of Zelda: A Link to the Past",
    "ゼルダの伝説 神々のトライフォース2" to "The Legend of Zelda: A Link Between Worlds",
    "ゼルダの伝説 神々のトライフォース & 4つの剣" to "The Legend of Zelda: A Link to the Past & Four Swords",
    "ゼルダの伝説 夢をみる島" to "The Legend of Zelda: Link's Awakening",
    "ゼルダの伝説 夢を見る島" to "The Legend of Zelda: Link's Awakening",
    "ゼルダの伝説 夢を見る島DX" to "The Legend of Zelda: Link's Awakening DX",
    "ゼルダの伝説 時のオカリナ" to "The Legend of Zelda: Ocarina of Time",
    "ゼルダの伝説 時のオカリナ 3D" to "The Legend of Zelda: Ocarina of Time 3D",
    "ゼルダの伝説 ムジュラの仮面" to "The Legend of Zelda: Majora's Mask",
    "ゼルダの伝説 ムジュラの仮面 3D" to "The Legend of Zelda: Majora's Mask 3D",
    "ゼルダの伝説 ふしぎの木の実 大地の章" to "The Legend of Zelda: Oracle of Seasons",
    "ゼルダの伝説 ふしぎの木の実 時空の章" to "The Legend of Zelda: Oracle of Ages",
    "ゼルダの伝説 ふしぎのぼうし" to "The Legend of Zelda: The Minish Cap",
    "ゼルダの伝説 夢幻の砂時計" to "The Legend of Zelda: Phantom Hourglass",
    "ゼルダの伝説 大地の汽笛" to "The Legend of Zelda: Spirit Tracks",
    "ゼルダの伝説 風のタクト HD" to "The Legend of Zelda: The Wind Waker HD",
    "ゼルダの伝説 スカイウォードソード" to "The Legend of Zelda: Skyward Sword",
    "ゼルダの伝説 ブレス オブ ザ ワイルド" to "The Legend of Zelda: Breath of the Wild",
    "スーパーマリオブラザーズ" to "Super Mario Bros.",
    "スーパー・マリオ・ブラザーズ" to "Super Mario Bros.",
    "スーパーマリオブラザーズ2" to "Super Mario Bros.: The Lost Levels",
    "スーパーマリオブラザーズ3" to "Super Mario Bros. 3",
    "スーパーマリオブラザーズDX" to "Super Mario Bros. Deluxe",
    "スーパーマリオランド" to "Super Mario Land",
    "スーパーマリオランド2 6つの金貨" to "Super Mario Land 2: 6 Golden Coins",
    "スーパーマリオランド3 ワリオランド" to "Wario Land: Super Mario Land 3",
    "スーパーマリオワールド" to "Super Mario World",
    "スーパーマリオ64" to "Super Mario 64",
    "スーパーマリオサンシャイン" to "Super Mario Sunshine",
    "スーパーマリオカート" to "Super Mario Kart",
    "マリオカート64" to "Mario Kart 64",
    "マリオカートアドバンス" to "Mario Kart: Super Circuit",
    "マリオカートDS" to "Mario Kart DS",
    "マリオカート7" to "Mario Kart 7",
    "マリオカート 7" to "Mario Kart 7",
    "マリオカート8" to "Mario Kart 8",
    "マリオカート8デラックス" to "Mario Kart 8 Deluxe",
    "ポケットモンスター 赤" to "Pokémon Red",
    "ポケットモンスター 緑" to "Pokémon Green",
    "ポケットモンスター 青" to "Pokémon Blue",
    "ポケットモンスター ピカチュウ" to "Pokémon Yellow",
    "ポケットモンスター 金" to "Pokémon Gold",
    "ポケットモンスター 銀" to "Pokémon Silver",
    "ポケットモンスター クリスタルバージョン" to "Pokémon Crystal",
    "ポケットモンスター ルビー" to "Pokémon Ruby",
    "ポケットモンスター サファイア" to "Pokémon Sapphire",
    "ポケットモンスター ダイヤモンド" to "Pokémon Diamond",
    "ポケットモンスター パール" to "Pokémon Pearl",
    "ポケットモンスター プラチナ" to "Pokémon Platinum",
    "ポケットモンスター 金 ハートゴールド" to "Pokémon HeartGold",
    "ポケットモンスター 銀 ソウルシルバー" to "Pokémon SoulSilver",
    "ポケットモンスター ブラック" to "Pokémon Black",
    "ポケットモンスター ブラック2" to "Pokémon Black 2",
    "ポケットモンスター ホワイト" to "Pokémon White",
    "ポケットモンスター ホワイト2" to "Pokémon White 2",
    "ポケットモンスター オメガルビー" to "Pokémon Omega Ruby",
    "ポケットモンスター アルファサファイア" to "Pokémon Alpha Sapphire",
    "ポケットモンスター ソード" to "Pokémon Sword",
    "ポケットモンスター シールド" to "Pokémon Shield",
    "パックマン" to "Pac-Man",
    "ドンキーコング" to "Donkey Kong",
    "アイスクライマー" to "Ice Climber",
    "ディグダグ" to "Dig Dug",
    "メタルスラッグ" to "Metal Slug",
    "メタルスラッグ 3" to "Metal Slug 3",
    "レミングス" to "Lemmings",
    "龍虎の拳" to "Art of Fighting",
    "獣王記" to "Altered Beast",
    "ダブルドラゴン" to "Double Dragon",
    "ぷよぷよ" to "Puyo Puyo",
    "ぷよぷよフィーバー" to "Puyo Pop Fever",
    "ボンバーマン" to "Bomberman",
    "スターソルジャー" to "Star Soldier",
    "パズルボブル" to "Puzzle Bobble",
    "ギャラガ" to "Galaga",
    "サッカー" to "Soccer",
    "テニス" to "Tennis",
    "ゴルフ" to "Golf",
    "斑鳩" to "Ikaruga",
)
