import argparse
import ast
from copy import deepcopy
import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

from catalog_source import build_catalog
from generate import check_coverage, digest, generated_catalog, plugin_actions, public_descriptor, validate


class CatalogTest(unittest.TestCase):
    def test_stable_digests_and_public_projection(self):
        first = generated_catalog()
        self.assertEqual(first, generated_catalog())
        for row in first["operations"]:
            public = public_descriptor(row)
            self.assertEqual(row["descriptorDigest"], digest(public))
            self.assertNotIn("binding", public)
            self.assertNotIn("adapterId", public)

    def test_unicode_and_decimal_canonical_fixture(self):
        value = dict(text="</script>\u0085\u2028\U0001f600\n", ratio=1e-7)
        self.assertEqual("41a0b7e8ade1eb99d22b7ddc893876e1a0c02d667f0ce1f664dca33ef223896c", digest(value))

    def test_generating_image_contract(self):
        catalog = generated_catalog()
        image = next(row for row in catalog["operations"] if row["operationId"] == "generating-image.generate.v1")
        self.assertEqual("1c81f4b002a88043b3900e87a8b5921859e08228c95f2f595dfacebd2c43f534", image["descriptorDigest"])
        self.assertEqual("job", image["executionMode"])
        self.assertEqual("textToImage", image["binding"]["action"])
        options = image["inputSchema"]["properties"]["option"]["properties"]
        self.assertEqual(16, options["width"]["multipleOf"])
        self.assertEqual(4294967295, options["seed"]["maximum"])

    def test_omniforest_contracts_cover_detection_and_segmentation(self):
        operations = {row["operationId"]: row for row in generated_catalog()["operations"]
                      if row["unitName"] == "OmniForest"}
        self.assertEqual({"omniforest.detect.v1", "omniforest.segment.v1"}, set(operations))
        for name, action in (("detect", "detection"), ("segment", "segment")):
            row = operations["omniforest." + name + ".v1"]
            self.assertEqual(dict(service="AIGC", action="pluginInvoke", handler="pluginRouter.invoke",
                                  method="execute", fixed=dict(action=action)), row["binding"])
            self.assertEqual("units.omniforest." + name, row["toolName"])
            self.assertEqual(["files"], row["inputSchema"]["required"])
            self.assertEqual(1, row["inputSchema"]["properties"]["files"]["maxItems"])
            self.assertEqual(["image/jpeg", "image/png"], row["inputMediaTypes"])

    def test_invalid_multiple_of_rejected(self):
        for value in (0, -16, True, "16", float("inf"), float("nan")):
            data = build_catalog()
            data["operations"][0]["inputSchema"]["properties"]["number"] = dict(type="integer", multipleOf=value)
            with self.assertRaisesRegex(ValueError, "multipleOf"):
                validate(data)
        data = build_catalog()
        data["operations"][0]["inputSchema"]["properties"]["content"]["multipleOf"] = 16
        with self.assertRaisesRegex(ValueError, "multipleOf"):
            validate(data)

    def test_nested_deployment_parameter_rejected(self):
        data = build_catalog()
        data["operations"][0]["inputSchema"]["properties"]["target"] = dict(
            type="object", properties=dict(instanceRef=dict(type="string", maxLength=128)),
            required=[], additionalProperties=False)
        with self.assertRaisesRegex(ValueError, "deployment field"):
            validate(data)

    def test_duplicates_unknown_dependencies_and_cycles_rejected(self):
        for change in ("duplicate", "missing", "cycle"):
            data = build_catalog()
            if change == "duplicate":
                data["operations"].append(deepcopy(data["operations"][0]))
            elif change == "missing":
                data["operations"][0]["dependencies"] = ["missing.v1"]
            else:
                data["operations"][0]["dependencies"] = [data["operations"][0]["operationId"]]
            with self.assertRaises(ValueError):
                validate(data)

    def test_unsupported_schema_keyword_and_unbounded_array_rejected(self):
        for change in ("keyword", "array"):
            data = build_catalog()
            schema = data["operations"][0]["inputSchema"]
            if change == "keyword":
                schema["$ref"] = "other.json"
            else:
                schema["properties"]["items"] = dict(type="array", items=dict(type="boolean"))
            with self.assertRaises(ValueError):
                validate(data)


class PluginActionsTest(unittest.TestCase):
    def actions(self, source):
        return plugin_actions(ast.parse("class Unit:\n" + source).body[0])

    def test_literal_and_annotated_declarations(self):
        for declaration in ('SUPPORTED_ACTIONS = ("detection", "segment")',
                            'SUPPORTED_ACTIONS: tuple = ("detection", "segment")'):
            with self.subTest(declaration=declaration):
                self.assertEqual({"detection", "segment"}, self.actions("    " + declaration))

    def test_dynamic_property_covers_both_configuration_branches(self):
        self.assertEqual({"detection", "segment"}, self.actions('''    @property
    def SUPPORTED_ACTIONS(self):
        return ("detection", "segment") if self.segmentEnabled else ("detection",)
'''))

    def test_conditional_returns_cover_each_branch(self):
        self.assertEqual({"detection", "segment", "other"}, self.actions('''    @property
    def SUPPORTED_ACTIONS(self):
        if self.segmentEnabled:
            return ("detection", "segment") if self.ready else ("detection",)
        return ("other",)
'''))

    def test_unresolved_or_invalid_actions_fail(self):
        for expression in ('lookup_actions()', 'self.actions', '"detection"', '("detection", 1)'):
            with self.subTest(expression=expression), self.assertRaisesRegex(ValueError, "plugin SUPPORTED_ACTIONS"):
                self.actions("    @property\n    def SUPPORTED_ACTIONS(self):\n        return " + expression)


class SourceCoverageTest(unittest.TestCase):
    python_root = None

    def setUp(self):
        if self.python_root is None:
            self.skipTest("Run with --python-root to validate the companion source checkout")
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.catalog = generated_catalog()
        files = {unit["source"]["module"].replace(".", "/") + ".py" for unit in self.catalog["units"]}
        files.update(("cube/unit_registry.py", "cube/aigc_action.py", "cube/aigc_service.py", "cube/cv_action.py"))
        files.update(("cube/chat_completion.py", "cube/plugin/router.py"))
        for path in (self.python_root / "plugins").glob("*/plugin.json"):
            files.add(str(path.relative_to(self.python_root)))
            entry_module = json.loads(path.read_text(encoding="utf-8"))["entry"].split(":")[0]
            files.add(str((path.parent / (entry_module.replace(".", "/") + ".py")).relative_to(self.python_root)))
        for file in files:
            destination = self.root / file
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(self.python_root / file, destination)
        check_coverage(self.catalog, self.root)

    def append(self, file, source):
        with (self.root / file).open("a", encoding="utf-8") as stream:
            stream.write("\n" + source + "\n")

    def test_new_unit_requires_contract(self):
        self.append("cube/unit_registry.py", "UNIT_SPECS += (UnitSpec('unit.new', 'newUnit', 'cube.new', 'NewUnit', ()),)")
        with self.assertRaisesRegex(ValueError, "built-in Unit coverage mismatch"):
            check_coverage(self.catalog, self.root)

    def test_new_action_requires_contract(self):
        path = self.root / "cube/aigc_action.py"
        source = path.read_text(encoding="utf-8").replace("class AIGCAction(object):", "class AIGCAction(object):\n    New = 'freshAction'")
        path.write_text(source, encoding="utf-8")
        self.append("cube/aigc_service.py", "actions.register(AIGCAction.New, self.freshAction)")
        with self.assertRaisesRegex(ValueError, "unmapped AIGC actions"):
            check_coverage(self.catalog, self.root)

    def test_new_plugin_unit_requires_contract(self):
        manifest = self.root / "plugins/omniforest/plugin.json"
        original = json.loads(manifest.read_text(encoding="utf-8"))
        changed = deepcopy(original)
        changed["provides"]["units"].append("NewForest")
        manifest.write_text(json.dumps(changed), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "plugin (Unit coverage|declaration) mismatch"):
            check_coverage(self.catalog, self.root)

    def test_each_dynamic_plugin_action_requires_contract(self):
        source = self.root / "plugins/omniforest/unit.py"
        original = source.read_text(encoding="utf-8")
        declaration = 'return ("detection", "segment") if self.segmentEnabled else ("detection",)'
        self.assertIn(declaration, original)
        for replacement in (
                'return ("detection", "segment", "freshAction") if self.segmentEnabled else ("detection",)',
                'return ("detection", "segment") if self.segmentEnabled else ("detection", "freshAction")'):
            with self.subTest(replacement=replacement):
                source.write_text(original.replace(declaration, replacement), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "plugin Action coverage mismatch.*freshAction"):
                    check_coverage(self.catalog, self.root)

    def test_missing_plugin_operation_fails_coverage(self):
        for name in ("detect", "segment"):
            with self.subTest(name=name):
                changed = deepcopy(self.catalog)
                changed["operations"] = [row for row in changed["operations"]
                                         if row["operationId"] != "omniforest." + name + ".v1"]
                with self.assertRaisesRegex(ValueError, "plugin Action coverage mismatch"):
                    check_coverage(changed, self.root)

    def test_new_cv_action_requires_contract(self):
        path = self.root / "cube/cv_action.py"
        path.write_text(path.read_text(encoding="utf-8").replace("class CVAction(object):",
                        "class CVAction(object):\n    New = 'freshAction'"), encoding="utf-8")
        self.append("cube/cv_service.py", "action = CVAction.New")
        with self.assertRaisesRegex(ValueError, "unmapped CV actions"):
            check_coverage(self.catalog, self.root)

    def test_cv_and_plugin_implementation_bindings_are_checked(self):
        source = self.root / "cube/cv_service.py"
        source.write_text(source.read_text(encoding="utf-8").replace("self.executor.submit(self.detectBarCode, dialect)",
                          "self.executor.submit(self.clipPaper, dialect)"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "CV action handler mismatch"):
            check_coverage(self.catalog, self.root)
        shutil.copyfile(self.python_root / "cube/cv_service.py", source)
        declaration = self.root / "plugins/omniforest/__init__.py"
        declaration.write_text(declaration.read_text(encoding="utf-8").replace('class_name="OmniForestUnit"',
                               'class_name="OtherUnit"'), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "plugin source declaration mismatch"):
            check_coverage(self.catalog, self.root)

    def test_literal_action_and_changed_handler_are_checked(self):
        self.append("cube/aigc_service.py", "actions.register('freshAction', self.freshAction)")
        with self.assertRaisesRegex(ValueError, "unmapped AIGC actions"):
            check_coverage(self.catalog, self.root)
        source = self.root / "cube/aigc_service.py"
        shutil.copyfile(self.python_root / "cube/aigc_service.py", source)
        source.write_text(source.read_text(encoding="utf-8").replace("AIGCAction.SemanticSearch, self.executeSemanticSearch",
                          "AIGCAction.SemanticSearch, self.executeRetrieveReRank"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "AIGC action handler mismatch"):
            check_coverage(self.catalog, self.root)

    def test_multimodal_dispatch_handler_is_checked(self):
        source = self.root / "cube/aigc_service.py"
        original = source.read_text(encoding="utf-8")
        registration = "AIGCAction.Multimodal, self.dispatchMultimodal"
        self.assertIn(registration, original)
        source.write_text(original.replace(registration, "AIGCAction.Multimodal, self.executeMultimodal"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "AIGC action handler mismatch: multimodal"):
            check_coverage(self.catalog, self.root)

    def test_new_public_method_requires_classification(self):
        path = self.root / "cube/unit_embedding.py"
        path.write_text(path.read_text(encoding="utf-8").replace("class EmbeddingUnit(CubeUnit):",
                        "class EmbeddingUnit(CubeUnit):\n    def freshOperation(self):\n        pass\n"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "unclassified public Unit methods"):
            check_coverage(self.catalog, self.root)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--python-root", type=Path)
    args, remaining = parser.parse_known_args()
    SourceCoverageTest.python_root = args.python_root
    unittest.main(argv=[sys.argv[0], *remaining])
