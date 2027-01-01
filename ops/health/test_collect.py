import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import collect


class HealthTests(unittest.TestCase):
    def test_changes_and_missing_interval(self):
        rows = [dict(at=at, checks={'api': ok}) for at, ok in
                [(10, True), (310, False), (610, False), (910, True), (2000, True)]]
        result = collect.history(rows, 2001)
        self.assertEqual([(c['code'], c['ok']) for c in result['changes']],
                         [('gap', False), ('api', True), ('api', False)])
        self.assertEqual(result['samples'][0]['at'], 2000)
        self.assertEqual(collect.history(rows, 100000)['samples'], [])

    def test_publication_failure_does_not_lose_local_history(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(collect, 'LOG', Path(tmp)), \
                patch.object(collect, 'run', return_value=None) as send:
            old = Path(tmp, '2025-01-01.jsonl')
            old.touch()
            row = dict(at=1798800000, checks={'api': True})
            with self.assertRaises(SystemExit):
                collect.log_and_publish(row)
            self.assertFalse(old.exists())
            self.assertEqual(json.loads(next(Path(tmp).glob('*.jsonl')).read_text()), row)
            send.return_value = b''
            collect.log_and_publish(dict(at=row['at'] + 300, checks={'api': False}))
            self.assertEqual(len(json.loads(send.call_args.kwargs['data'])['samples']), 2)


if __name__ == '__main__':
    unittest.main()
