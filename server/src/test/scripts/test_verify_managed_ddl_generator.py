#!/usr/bin/env python3
"""Check QName-valued attributes on the exact incremental requests sent by acceptance."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from xml.dom import Node, minidom

ROOT = Path(os.environ["CUBITUS_TEST_ROOT"]) if "CUBITUS_TEST_ROOT" in os.environ else Path(__file__).resolve().parents[4]
SCRIPT = ROOT / "server/src/test/scripts/verify-managed-ddl.sh"
FIXTURE = ROOT / "server/src/test/resources/managed/create-full-database.xml.template"
ENGINE = "http://schemas.microsoft.com/analysisservices/2003/engine"
XSD = "http://www.w3.org/2001/XMLSchema"
XSI = "http://www.w3.org/2001/XMLSchema-instance"
ORDER = ("DataSources", "DataSourceViews", "Dimensions", "Roles", "Cubes", "DatabasePermissions")


def elements(parent):
    return [child for child in parent.childNodes if child.nodeType == Node.ELEMENT_NODE]


def qname(element, value):
    prefix, separator, local = value.partition(":")
    if not separator:
        local, prefix = prefix, ""
    declaration = "xmlns:" + prefix if prefix else "xmlns"
    node = element
    while node and node.nodeType == Node.ELEMENT_NODE:
        if node.hasAttribute(declaration):
            return node.getAttribute(declaration), local
        node = node.parentNode
    return None, local


def qname_attributes(element):
    result = []
    for node in [element, *element.getElementsByTagName("*")]:
        if node.hasAttributeNS(XSI, "type"):
            result.append((node.localName, "xsi:type", qname(node, node.getAttributeNS(XSI, "type"))))
        if node.namespaceURI == XSD:
            for name in ("type", "ref", "refer"):
                if node.hasAttribute(name):
                    result.append((node.localName, "xsd:" + name, qname(node, node.getAttribute(name))))
    return result


class IncrementalQNameTest(unittest.TestCase):
    def test_all_generated_requests_preserve_qname_types(self):
        script = SCRIPT.read_text()
        marker = 'python3 -B - "$tmp/create-full.xml" "$tmp" <<\'PY\'\n'
        self.assertEqual(script.count(marker), 1)
        generator = script.split(marker, 1)[1].split("\nPY\n", 1)[0]
        original = minidom.parse(str(FIXTURE))
        database = original.getElementsByTagNameNS(ENGINE, "Database")[0]
        wrappers = {node.localName: node for node in elements(database)}
        objects = [obj for group in ORDER if group in wrappers for obj in elements(wrappers[group])]
        expected = [qname_attributes(obj) for obj in objects]
        self.assertTrue(any(kind == "xsi:type" for item in expected for _, kind, _ in item))
        self.assertTrue(any(kind == "xsd:type" for item in expected for _, kind, _ in item))
        self.assertTrue(any(kind == "xsd:refer" for item in expected for _, kind, _ in item))
        self.assertTrue(all(uri for item in expected for _, _, (uri, _) in item))
        with tempfile.TemporaryDirectory(prefix="cubitus-generator-test-") as temporary:
            subprocess.run([sys.executable, "-B", "-c", generator, str(FIXTURE), temporary], check=True)
            requests = sorted(Path(temporary).glob("incremental-*.xml"))
            self.assertEqual(len(requests), len(objects))
            for obj, source_types, request in zip(objects, expected, requests):
                document = minidom.parse(str(request))
                definitions = document.getElementsByTagNameNS(ENGINE, "ObjectDefinition")
                self.assertEqual(len(definitions), 1, request.name)
                generated = elements(definitions[0])
                self.assertEqual(len(generated), 1, request.name)
                self.assertEqual(generated[0].localName, obj.localName, request.name)
                self.assertEqual(qname_attributes(generated[0]), source_types, request.name)


if __name__ == "__main__":
    unittest.main()
