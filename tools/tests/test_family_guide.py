"""Family route is additive, available immediately and never grants rewards."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from build_book import load_content


class FamilyGuideTests(unittest.TestCase):
    def test_eight_independent_chapters_with_recipe_links(self):
        chapters, translations = load_content()
        family = [c for c in chapters if c['section'] == 'family']
        self.assertEqual(len(family), 8)
        self.assertEqual(len({c['map'] for c in family}), 8)
        for chapter in family:
            self.assertGreaterEqual(len(chapter['quests']), 3)
            self.assertIn(chapter['id'], translations)
            for quest in chapter['quests']:
                self.assertFalse(quest.get('deps'))
                self.assertFalse(quest.get('any_deps'))
                self.assertFalse(quest.get('tasks'))
                self.assertFalse(quest.get('rewards', {}).get('items'))
                self.assertEqual(quest.get('rewards', {}).get('xp', 0), 0)
        self.assertTrue(any(q.get('recipes') for c in family for q in c['quests']))

    def test_old_ids_retained(self):
        import json
        baseline = json.loads((Path(__file__).parent / 'legacy_quest_ids.json').read_text())
        chapters, _ = load_content()
        current = {c['id'] + '/' + q['id'] for c in chapters for q in c['quests']}
        self.assertTrue(set(baseline) <= current)


if __name__ == '__main__':
    unittest.main()
