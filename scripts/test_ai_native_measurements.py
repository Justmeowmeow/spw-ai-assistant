import importlib.util
import json
import unittest
from pathlib import Path


def load(name):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


metrics = load("summarize-request-metrics")
routes = load("verify-browsing-routes")


class MeasurementScriptsTest(unittest.TestCase):
    def test_summary_exports_only_whitelisted_numeric_values(self):
        row = dict(schema_version=1, protocol="responses", outcome="returned", elapsed_ms=10,
                   first_final_text_ms=5, request_body_bytes=100, task_success="private text", api_key="private key")
        result = metrics.summarize(["sensitive unrelated line", "[Aura] request_metrics " + json.dumps(row)])
        self.assertEqual(1, result["requests"])
        self.assertIsNone(result["task_success_rate"])
        self.assertNotIn("private", json.dumps(result))
        self.assertEqual(10, result["protocols"]["responses"]["numeric_summary"]["elapsed_ms"]["p95"])

    def test_summary_rejects_malformed_and_negative_or_non_numeric_records(self):
        rows = ["[]", "null", "invalid", json.dumps(dict(schema_version=1, protocol="anthropic", outcome="returned", elapsed_ms=-1)),
                json.dumps(dict(schema_version=1, protocol="anthropic", outcome="returned", elapsed_ms=True))]
        result = metrics.summarize("[Aura] request_metrics " + row for row in rows)
        self.assertEqual(5, result["invalid_metric_records"])
        self.assertEqual(0, result["requests"])

    def test_percentiles_and_null_samples(self):
        self.assertEqual(2, metrics.percentile([1, 2, 3, 4], 0.5))
        self.assertEqual(4, metrics.percentile([1, 2, 3, 4], 0.95))
        self.assertIsNone(metrics.percentile([], 0.5))

    def test_route_validation_checks_getter_binding_and_extra_fields(self):
        fixture = """private final java.lang.String id;
  public final java.lang.String getId();
    Code:
         0: aload_0
         1: getfield #1 // Field id:Ljava/lang/String;
         4: areturn
  public final int hashCode();
"""
        self.assertEqual(["id"], routes.inspect_route(fixture, {"id": "getId"})["fields"])
        with self.assertRaises(ValueError):
            routes.inspect_route(fixture.replace("// Field id:", "// Field other:"), {"id": "getId"})
        with self.assertRaises(ValueError):
            routes.inspect_route(fixture + "private final java.lang.String selection;", {"id": "getId"})


if __name__ == "__main__":
    unittest.main()
