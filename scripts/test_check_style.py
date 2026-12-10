# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0
"""Unit tests for scripts/check_style.py lexer and production guard edge cases."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_style  # noqa: E402


class CheckStyleLexerAndGuardsTest(unittest.TestCase):
    def test_block_comment_before_non_null_assert_is_caught(self):
        lines = ["/* inline note */ val x = foo!!"]
        lexed = check_style.lex_kotlin_lines(lines)
        found = check_style.problems(lines[0], production=True, lexed_code=lexed[0])
        self.assertTrue(any("!!" in p for p in found), f"Expected !! finding, got {found}")

    def test_block_comment_containing_bang_bang_is_not_flagged(self):
        lines = ["val x = 1 /* not real !! */"]
        lexed = check_style.lex_kotlin_lines(lines)
        found = check_style.problems(lines[0], production=True, lexed_code=lexed[0])
        self.assertEqual([], found)

    def test_nested_block_comments_do_not_corrupt_brace_tracking(self):
        body = ["    val a = 1 /* outer /* nested } */ still comment */"] * 205
        lines = ["@Composable", "fun BigNested() {"] + body + ["}"]
        found = check_style.composable_length_violations("Nested.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("BigNested", found[0])

    def test_non_null_assert_inside_string_template_is_caught(self):
        lines = ['val msg = "hello ${user!!}"']
        lexed = check_style.lex_kotlin_lines(lines)
        found = check_style.problems(lines[0], production=True, lexed_code=lexed[0])
        self.assertTrue(any("!!" in p for p in found), f"Expected !! inside template, got {found}")

    def test_non_null_assert_inside_raw_string_template_is_caught(self):
        lines = ['val sql = """', 'SELECT ${table!!}', '"""']
        lexed = check_style.lex_kotlin_lines(lines)
        found = check_style.problems(lines[1], production=True, lexed_code=lexed[1])
        self.assertTrue(any("!!" in p for p in found), f"Expected !! inside raw template, got {found}")

    def test_literal_bang_bang_in_string_is_not_flagged(self):
        lines = ['val ok = "ready!!"', 'val raw = """', 'bang!!', '"""']
        lexed = check_style.lex_kotlin_lines(lines)
        for line, code in zip(lines, lexed):
            self.assertEqual([], check_style.problems(line, production=True, lexed_code=code))

    def test_same_line_composable_fun_is_measured(self):
        lines = ["@Composable fun SameLine() {"] + ["    val x = 1"] * 200 + ["}"]
        found = check_style.composable_length_violations("SameLine.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("SameLine", found[0])

    def test_preceding_annotation_on_composable_line_is_measured(self):
        lines = ["@OptIn(ExperimentalLayoutApi::class) @Composable", "fun OptInComp() {"] + ["    val x = 1"] * 200 + ["}"]
        found = check_style.composable_length_violations("OptIn.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("OptInComp", found[0])

    def test_comment_and_multiline_annotation_between_composable_and_fun(self):
        lines = [
            "@Composable",
            "// explanation comment",
            "@Suppress(",
            '    "LongParameterList",',
            ")",
            "fun AnnotatedComp() {",
        ] + ["    val x = 1"] * 200 + ["}"]
        found = check_style.composable_length_violations("Annotated.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("AnnotatedComp", found[0])

    def test_expression_bodied_composable_is_measured(self):
        lines = ["@Composable", "fun ExprComp() = Box {"] + ["    val x = 1"] * 200 + ["}"]
        found = check_style.composable_length_violations("Expr.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("ExprComp", found[0])

    def test_multiline_unchecked_cast_suppression_is_caught(self):
        lines = [
            "@Suppress(",
            '    "DEPRECATION",',
            '    "UNCHECKED_CAST",',
            ")",
            "fun castIt(x: Any): String = x as String",
        ]
        found = check_style.unchecked_cast_violations("Cast.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("Cast.kt:3:", found[0])

    def test_commented_unchecked_cast_is_not_flagged(self):
        lines = ['// @Suppress("UNCHECKED_CAST")', '/* @Suppress("UNCHECKED_CAST") */']
        self.assertEqual([], check_style.unchecked_cast_violations("Comment.kt", lines))

    def test_non_composable_function_length_violation_is_caught(self):
        lines = ["fun giantHelper() {"] + ["    val x = 1"] * 200 + ["}"]
        found = check_style.function_length_violations("Helper.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("function `giantHelper`", found[0])

    def test_short_clean_composable_passes(self):
        lines = ["@Composable", "fun SmallCard() {", "    val x = 1", "}"]
        self.assertEqual([], check_style.function_length_violations("Small.kt", lines))

    def test_default_lambda_param_on_signature_line_does_not_bypass_length_guard(self):
        lines = ["@Composable fun BigWithDefault(onClick: () -> Unit = {}) {"] + ["    val x = 1"] * 205 + ["}"]
        found = check_style.composable_length_violations("DefaultLambda.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("BigWithDefault", found[0])

    def test_default_param_with_equals_does_not_bypass_expr_body_guard(self):
        lines = ["@Composable fun BigExpr(flag: Boolean = true) = Box {"] + ["    val x = 1"] * 205 + ["}"]
        found = check_style.composable_length_violations("DefaultExpr.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("BigExpr", found[0])

    def test_escaped_single_quote_char_literal_is_lexed_cleanly(self):
        lines = ["val q = '\\'' + foo!!"]
        lexed = check_style.lex_kotlin_lines(lines)
        found = check_style.problems(lines[0], production=True, lexed_code=lexed[0])
        self.assertTrue(any("!!" in p for p in found), f"Expected !! after escaped quote, got {found}")

    def test_suppress_with_paren_inside_string_still_catches_unchecked_cast(self):
        lines = ['@Suppress("foo)", "UNCHECKED_CAST")', "fun bad(x: Any) = x as String"]
        found = check_style.unchecked_cast_violations("Paren.kt", lines)
        self.assertEqual(1, len(found))

    def test_nested_generic_bounds_extracts_real_function_name(self):
        lines = ["fun <T : Comparable<T>> List<T>.sortBig() {"] + ["    val x = 1"] * 205 + ["}"]
        found = check_style.function_length_violations("Generic.kt", lines)
        self.assertEqual(1, len(found))
        self.assertIn("List<T>.sortBig", found[0])

    def test_run_blocking_inside_suspend_fun_is_flagged(self):
        lines = [
            "suspend fun loadData(): Int {",
            "    return runBlocking { 42 }",
            "}",
            "fun syncBoundary(): Int = runBlocking { 1 }",
        ]
        lexed = check_style.lex_kotlin_lines(lines)
        found = check_style.run_blocking_in_suspend_violations("Sample.kt", lexed)
        self.assertEqual(1, len(found))
        self.assertIn("Sample.kt:2", found[0])

    def test_mutable_state_pair_pattern_catches_tuple_state(self):
        self.assertIsNotNone(check_style.MUTABLE_PAIR_STATE.search("var x by remember { mutableStateOf<Pair<Int, Int>?>(null) }"))
        self.assertIsNotNone(check_style.MUTABLE_PAIR_STATE.search("val t = mutableStateOf<Triple<String, Int, Boolean>?>(null)"))
        self.assertIsNotNone(check_style.MUTABLE_PAIR_STATE.search("var spot by remember { mutableStateOf(place.x to place.y) }"))
        self.assertIsNotNone(check_style.MUTABLE_PAIR_STATE.search("var counts by remember { mutableStateOf(Triple(0, 0, 0)) }"))
        self.assertIsNotNone(check_style.MUTABLE_PAIR_STATE.search("var p by remember { mutableStateOf(Pair(1, 2)) }"))
        self.assertIsNone(check_style.MUTABLE_PAIR_STATE.search("var x by remember { mutableStateOf<NamedState?>(null) }"))
        self.assertIsNone(check_style.MUTABLE_PAIR_STATE.search('var m by remember { mutableStateOf(mapOf("a" to 1)) }'))
        self.assertTrue(any("Pair or Triple" in p for p in check_style.problems(
            "var spot by remember { mutableStateOf(place.x to place.y) }", production=True,
        )))
        self.assertFalse(any("Pair or Triple" in p for p in check_style.problems(
            'var m by remember { mutableStateOf(mapOf("a" to 1)) }', production=True,
        )))

    def test_numeric_suffix_prod_file_guard(self):
        bad = check_style.numeric_suffix_prod_file_violations([
            "app/src/main/java/com/goldenageretro/launcher/NewPanel1299.kt",
            "app/src/main/java/com/goldenageretro/launcher/smb/Md4.kt",
            "core/peer/src/main/kotlin/com/goldenageretro/peer/Bip340.kt",
            "app/src/test/java/com/goldenageretro/launcher/LegacyTest1299.kt",
        ])
        self.assertEqual(1, len(bad), bad)
        self.assertIn("NewPanel1299.kt", bad[0])

    def test_problems_flags_long_lines_inline_project_types_and_unreasoned_suppress(self):
        long_line = "val x = \"" + ("a" * 130) + "\""
        self.assertTrue(any("120 columns" in p for p in check_style.problems(long_line, production=True)))
        url_line = "// https://example.com/" + ("a" * 130)
        self.assertFalse(any("120 columns" in p for p in check_style.problems(url_line, production=True)))
        inline_type = "val f = com.goldenageretro.persistence.LibraryShelf.open(ctx)"
        self.assertTrue(any("inline" in p for p in check_style.problems(inline_type, production=True)))
        self.assertTrue(any("suppression without its reason" in p for p in check_style.problems('@Suppress("DEPRECATION")', production=True)))
        self.assertFalse(any("suppression without its reason" in p for p in check_style.problems('@Suppress("DEPRECATION") // API 30 min', production=True)))


if __name__ == "__main__":
    unittest.main()
