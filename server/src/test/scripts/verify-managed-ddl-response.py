#!/usr/bin/env python3
"""Structural response checks for Phase 3 managed XMLA acceptance."""

import json
from decimal import Decimal
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
XMLA = "urn:schemas-microsoft-com:xml-analysis"
EMPTY = XMLA + ":empty"
ROWSET = XMLA + ":rowset"
DATASET = XMLA + ":mddataset"
ENGINE = "http://schemas.microsoft.com/analysisservices/2003/engine"
XSD = "http://www.w3.org/2001/XMLSchema"


def local(element):
    return element.tag.rsplit("}", 1)[-1]


def parse(path):
    return ET.parse(path).getroot()


def faults(root):
    return [element for element in root.iter() if element.tag == f"{{{SOAP}}}Fault"]

def soap_body(root):
    assert root.tag == f"{{{SOAP}}}Envelope", "expected SOAP 1.1 Envelope"
    bodies = [child for child in root if child.tag == f"{{{SOAP}}}Body"]
    headers = [child for child in root if child.tag == f"{{{SOAP}}}Header"]
    assert len(bodies) == 1 and len(headers) <= 1
    assert len(root) == len(bodies) + len(headers), "unexpected SOAP envelope child"
    return bodies[0]


def response_return(root, response_name):
    body = soap_body(root)
    assert len(body) == 1 and body[0].tag == f"{{{XMLA}}}{response_name}", \
        f"expected exactly one {response_name}"
    response = body[0]
    assert len(response) == 1 and response[0].tag == f"{{{XMLA}}}return"
    return response[0]


def assert_ddl_success(root):
    assert not faults(root), "SOAP Fault returned for successful DDL"
    returned = response_return(root, "ExecuteResponse")
    assert len(returned) == 1 and returned[0].tag == f"{{{EMPTY}}}root", \
        "DDL response must contain the XMLA empty result"
    result = returned[0]
    assert len(result) == 0 and not (result.text or "").strip(), "DDL response must be empty"


def assert_fault(root, code):
    body = soap_body(root)
    assert len(body) == 1 and body[0].tag == f"{{{SOAP}}}Fault", "expected exactly one SOAP Fault"
    fault = body[0]
    categories = {value for element in fault.iter()
                  for name, value in element.attrib.items() if local_name(name) == "ErrorCode"}
    faultcodes = [(element.text or "").strip() for element in fault if local(element) == "faultcode"]
    assert len(faultcodes) == 1 and faultcodes[0], "expected exactly one SOAP faultcode"
    qualified = faultcodes[0].rsplit(":", 1)[-1]
    if "." in qualified:
        classification, category = qualified.split(".", 1)
        assert classification in ("Client", "Server") and category
        categories.add(category)
    else:
        assert qualified in ("Client", "Server")
    assert categories == {code}, f"expected exact fault category {code}, got {sorted(categories)}"


def assert_fault_detail(root, code, message):
    assert_fault(root, code)
    fault = faults(root)[0]
    if code == "DDLBootstrapProtected":
        faultcode = next(element for element in fault if local(element) == "faultcode")
        assert (faultcode.text or "").strip().rsplit(":", 1)[-1] == "Client.DDLBootstrapProtected"
    descriptions = [(element.text or "").strip() for element in fault.iter()
                    if local(element) == "desc"]
    assert descriptions == [f"The Mondrian XML: {message}"], \
        "SOAP Fault did not identify the expected safe rejection cause"


def local_name(name):
    return name.rsplit("}", 1)[-1]


def assert_discovery(root, database_id, cube_id, expansion=None):
    assert not faults(root), "SOAP Fault returned for managed discovery"
    returned = response_return(root, "DiscoverResponse")
    assert len(returned) == 1 and returned[0].tag == f"{{{ROWSET}}}root"
    rowset = returned[0]
    children = list(rowset)
    assert all(child.tag in (f"{{{XSD}}}schema", f"{{{ROWSET}}}row") for child in children)
    values = [element.text for row in children if row.tag == f"{{{ROWSET}}}row"
              for element in row if element.tag == f"{{{ROWSET}}}METADATA"]
    assert len(values) == 1 and values[0], "expected one METADATA value"
    model = ET.fromstring(values[0])
    serialized = ET.tostring(model, encoding="unicode")
    for forbidden in ("Password", "Ciphertext", "nonce", "__cubitus_mg_"):
        assert forbidden not in serialized, f"private value exposed: {forbidden}"
    if expansion == "ReferenceOnly":
        assert model.tag == f"{{{ENGINE}}}Object" and not model.attrib
        assert not (model.text or "").strip() and len(model) == 1
        reference = model[0]
        assert reference.tag == f"{{{ENGINE}}}DatabaseID" and not reference.attrib and len(reference) == 0
        assert reference.text == database_id and not (reference.tail or "").strip()
        return model
    assert model.tag == f"{{{ENGINE}}}Database", "metadata is not canonical ASSL Database"
    ids = [element.text for element in model.iter() if local(element) == "ID"]
    assert database_id in ids
    if expansion in (None, "ExpandObject", "ExpandFull"):
        assert cube_id in ids
    connections = [element for element in model.iter() if element.tag == f"{{{ENGINE}}}ConnectionString"]
    if expansion in ("ExpandObject", "ExpandFull"):
        assert len(connections) == 1
    expected_connection = "JdbcUrl=jdbc:postgresql://managed-warehouse:5432/hello_world;JdbcDriver=org.postgresql.Driver"
    assert all(not element.attrib and len(element) == 0 and element.text == expected_connection
               for element in connections), "unexpected public DataSource connection metadata"
    assert serialized.count("jdbc:postgresql") == len(connections)
    if expansion == "ObjectProperties":
        assert any(local(element) == "Name" for element in model.iter()) and cube_id not in ids
    elif expansion == "ExpandFull":
        assert {"SalesAmount", "Quantity"} <= set(ids)
        path = lambda name: f"{{{ENGINE}}}{name}"
        dimensions = [dimension for dimension in model.findall(f"./{path('Dimensions')}/{path('Dimension')}")
                      if dimension.findtext(path("ID")) == "Product"]
        assert len(dimensions) == 1, "expected the fixture Product dimension"
        attributes = [attribute for attribute in dimensions[0].findall(f"./{path('Attributes')}/{path('Attribute')}")
                      if attribute.findtext(path("ID")) == "ProductName"]
        assert len(attributes) == 1, "expected the fixture ProductName attribute"
        attribute = attributes[0]
        key_types = attribute.findall(f"./{path('KeyColumns')}/{path('KeyColumn')}/{path('DataType')}")
        name_types = attribute.findall(f"./{path('NameColumn')}/{path('DataType')}")
        assert len(key_types) == 1 and key_types[0].text == "Integer"
        assert len(name_types) == 1 and name_types[0].text == "String"
    return model


def assert_secret_absent(response_path, secret_path):
    response = Path(response_path).read_bytes()
    secret = Path(secret_path).read_bytes().removesuffix(b"\n").removesuffix(b"\r")
    assert secret, "secret fixture must not be empty"
    assert secret not in response, "generated secret leaked into a public XMLA response"


def assert_members(root, expected, subject):
    assert not faults(root), "SOAP Fault returned for managed member discovery"
    returned = response_return(root, "DiscoverResponse")
    assert len(returned) == 1 and returned[0].tag == f"{{{ROWSET}}}root"
    children = list(returned[0])
    assert all(element.tag in (f"{{{XSD}}}schema", f"{{{ROWSET}}}row") for element in children), \
        "unexpected member rowset child"
    rows = [element for element in children if element.tag == f"{{{ROWSET}}}row"]
    actual = []
    ordinals = set()
    for row in rows:
        fields = {}
        for field in row:
            assert field.tag.startswith(f"{{{ROWSET}}}"), "wrong member rowset namespace"
            name = local(field)
            assert name not in fields, "duplicate member rowset field"
            fields[name] = (field.text or "").strip()
        for required in ("MEMBER_UNIQUE_NAME", "MEMBER_CAPTION", "HIERARCHY_UNIQUE_NAME",
                         "LEVEL_UNIQUE_NAME", "MEMBER_ORDINAL"):
            assert fields.get(required), f"missing {required}"
        assert fields["HIERARCHY_UNIQUE_NAME"] == "[Product]"
        assert fields["LEVEL_UNIQUE_NAME"] == "[Product].[Product]"
        ordinal = fields["MEMBER_ORDINAL"]
        assert ordinal.isascii() and ordinal.isdecimal() and int(ordinal) >= 0
        assert int(ordinal) not in ordinals, "duplicate member ordinal"
        ordinals.add(int(ordinal))
        assert fields["MEMBER_CAPTION"] == fields["MEMBER_UNIQUE_NAME"].removeprefix("[Product].[").removesuffix("]")
        actual.append(fields["MEMBER_UNIQUE_NAME"])
    assert actual == expected["subjects"][subject]["members"], \
        f"member visibility mismatch for {subject}: {actual!r}"


def assert_execute(root, expected, subject):
    assert not faults(root), "SOAP Fault returned for managed Execute"
    returned = response_return(root, "ExecuteResponse")
    assert len(returned) == 1 and returned[0].tag == f"{{{DATASET}}}root"
    dataset = returned[0]
    allowed = {f"{{{DATASET}}}OlapInfo", f"{{{DATASET}}}Axes", f"{{{DATASET}}}CellData"}
    assert all(child.tag in allowed for child in dataset), "unexpected multidimensional dataset element"
    axis_nodes = [child for child in dataset if child.tag == f"{{{DATASET}}}Axes"]
    cell_nodes = [child for child in dataset if child.tag == f"{{{DATASET}}}CellData"]
    assert len(axis_nodes) == len(cell_nodes) == 1
    axes, cells = axis_nodes[0], cell_nodes[0]
    positions = {}
    for axis in axes:
        if axis.tag != f"{{{DATASET}}}Axis" or axis.get("name") not in ("Axis0", "Axis1", "SlicerAxis"):
            raise AssertionError("unexpected axis")
        name = axis.get("name")
        assert name not in positions, "duplicate axis"
        assert len(axis) == 1 and axis[0].tag == f"{{{DATASET}}}Tuples"
        tuples = axis[0]
        if name == "SlicerAxis":
            # This query has no WHERE clause and both hierarchies are on axes.
            assert len(tuples) == 1 and tuples[0].tag == f"{{{DATASET}}}Tuple" and len(tuples[0]) == 0
            assert not (tuples[0].text or "").strip()
            positions[name] = []
            continue
        values = []
        for position in tuples:
            assert position.tag == f"{{{DATASET}}}Tuple"
            members = [member for member in position if member.tag == f"{{{DATASET}}}Member"]
            assert len(members) == len(position) and members
            names = [value for member in members
                     for value in member if value.tag == f"{{{DATASET}}}UName"]
            assert len(names) == 1 and names[0].text and names[0].text.strip() == names[0].text
            values.append(names[0].text)
        positions[name] = values
    assert {"Axis0", "Axis1"} <= positions.keys()
    assert set(positions) <= {"Axis0", "Axis1", "SlicerAxis"}
    assert positions.get("Axis0") == ["[Measures].[Sales Amount]", "[Measures].[Quantity]"]
    wanted = expected["subjects"][subject]["cells"]
    assert positions.get("Axis1") == list(wanted), f"row axis mismatch for {subject}"
    width = len(positions["Axis0"])
    assert len(cells) == width * len(positions["Axis1"])
    seen = set()
    for cell in cells:
        assert cell.tag == f"{{{DATASET}}}Cell", "unexpected CellData child"
        raw = cell.get("CellOrdinal", "")
        assert raw.isascii() and raw.isdecimal()
        ordinal = int(raw)
        assert ordinal not in seen and 0 <= ordinal < len(cells)
        seen.add(ordinal)
        assert all(child.tag.startswith(f"{{{DATASET}}}") for child in cell)
        values = [child for child in cell if child.tag == f"{{{DATASET}}}Value"]
        assert len(values) == 1 and values[0].text
        value = values[0]
        number = Decimal(value.text)
        product = positions["Axis1"][ordinal // width]
        measure = positions["Axis0"][ordinal % width]
        assert number.is_finite() and number == Decimal(wanted[product][measure])
    assert seen == set(range(len(cells))), "missing cell ordinal"


def assert_sql_json(path, expected_path):
    actual = json.loads(Path(path).read_text(encoding="utf-8"))
    expected = json.loads(Path(expected_path).read_text(encoding="utf-8"))
    assert actual == expected, f"metadata SQL summary differs: {actual!r}"


def main(argv):
    if len(argv) < 3:
        raise SystemExit("usage: verify-managed-ddl-response.py MODE RESPONSE [EXPECTED ...]")
    mode, source = argv[1:3]
    root = parse(source) if mode not in ("sql-json", "secret-free") else None
    if mode == "ddl-success":
        assert_ddl_success(root)
    elif mode == "fault":
        assert len(argv) == 4
        assert_fault(root, argv[3])
    elif mode == "fault-detail":
        assert len(argv) == 5
        assert_fault_detail(root, argv[3], argv[4])
    elif mode == "discovery":
        assert len(argv) in (5, 6)
        assert_discovery(root, argv[3], argv[4], argv[5] if len(argv) == 6 else None)
    elif mode == "execute":
        assert len(argv) == 5
        assert_execute(root, json.loads(Path(argv[3]).read_text(encoding="utf-8")), argv[4])
    elif mode == "members":
        assert len(argv) == 5
        assert_members(root, json.loads(Path(argv[3]).read_text(encoding="utf-8")), argv[4])
    elif mode == "sql-json":
        assert len(argv) == 4
        assert_sql_json(source, argv[3])
    elif mode == "secret-free":
        assert len(argv) == 4
        assert_secret_absent(source, argv[3])
    else:
        raise SystemExit(f"unknown mode: {mode}")
    print(f"PASS: {mode}")


if __name__ == "__main__":
    main(sys.argv)
