"""Unit tests for the bench's text normalization and error rates: python3 -m unittest bench/voice/test_textnorm.py"""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import textnorm  # noqa: E402


class NormalizeTest(unittest.TestCase):
    def test_case_yo_and_punctuation(self):
        self.assertEqual(textnorm.normalize("Ещё раз, Привет!  Как дела?"), "еще раз привет как дела")

    def test_hyphen_splits(self):
        self.assertEqual(textnorm.normalize("Что-то"), "что то")

    @unittest.skipIf(textnorm.num2words is None, "num2words not installed")
    def test_digits_become_words(self):
        self.assertEqual(textnorm.normalize("Будильник на 7"), "будильник на семь")
        self.assertEqual(textnorm.normalize("через 20 минут"), "через двадцать минут")


    def test_brands_in_latin_and_cyrillic_are_one_word(self):
        self.assertEqual(textnorm.normalize("Открой WhatsApp!"), "открой вотсап")
        self.assertEqual(textnorm.normalize("открой ватсап"), "открой вотсап")
        self.assertEqual(textnorm.normalize("включи Wi-Fi"), "включи вайфай")
        self.assertEqual(textnorm.normalize("включи вай фай"), "включи вайфай")
        self.assertEqual(textnorm.normalize("открой Google Maps"), "открой гугл мапс")
        # Only whole words: "инстанция" is not "инста".
        self.assertEqual(textnorm.normalize("инстанция"), "инстанция")

    @unittest.skipIf(textnorm.num2words is None, "num2words not installed")
    def test_phone_number_groups_become_words(self):
        self.assertEqual(
            textnorm.normalize("+375 29 123-45-67"),
            "триста семьдесят пять двадцать девять сто двадцать три сорок пять шестьдесят семь",
        )


class RatesTest(unittest.TestCase):
    def test_exact(self):
        c = textnorm.counts("открой телеграм", "Открой Телеграм.")
        self.assertEqual(c["word_errors"], 0)
        self.assertTrue(c["exact"])

    def test_one_substitution(self):
        c = textnorm.counts("позвони сергею", "позвони сергей")
        self.assertEqual((c["word_errors"], c["words"]), (1, 2))
        self.assertEqual(c["char_errors"], 1)

    def test_deletion_and_insertion(self):
        self.assertEqual(textnorm.counts("а б в", "а в")["word_errors"], 1)
        self.assertEqual(textnorm.counts("а б", "а б в г")["word_errors"], 2)

    def test_rates_are_pooled(self):
        r = textnorm.rates([textnorm.counts("а б", "а б"), textnorm.counts("в г", "в д")])
        self.assertAlmostEqual(r["wer"], 0.25)
        self.assertEqual(r["exact"], 0.5)


if __name__ == "__main__":
    unittest.main()
