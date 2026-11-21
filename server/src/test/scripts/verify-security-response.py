#!/usr/bin/env python3
"""Structurally validate Phase 2 XMLA security acceptance responses."""

import argparse
import base64
from decimal import Decimal
import importlib.util
import io
import json
from pathlib import Path
import xml.etree.ElementTree as ET

SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
XMLA = "urn:schemas-microsoft-com:xml-analysis"
ROWSET = XMLA + ":rowset"
ACCESS_DENIED_FAULT = "XMLA connection with role must be authenticated"
FAULT_KINDS = {
    "access-denied": ("Client.00HSBC02", ACCESS_DENIED_FAULT),
    "bad-restrictions": (
        "Client.00HSBB05", "XMLA SOAP bad Discover Restrictions element"),
    "unknown-catalog": (
        "Client.00HSBC01", "XMLA connection datasource not found"),
    "bad-session": (
        "Client.00HSHB01", "Bad Session Id, re-start session"),
    "soap-credentials": (
        "Client.00CHHA02", "Error in Callback processHttpHeader Authorization"),
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def one(parent, tag):
    matches = parent.findall(tag)
    require(len(matches) == 1, "Expected exactly one XML element")
    return matches[0]


def phase_zero_validator():
    path = Path(__file__).with_name("verify-hello-world-response.py")
    spec = importlib.util.spec_from_file_location("cubitus_hello_world_validator", path)
    require(spec is not None and spec.loader is not None, "Validator import failed")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def envelope(response):
    root = ET.parse(response).getroot()
    require(root.tag == f"{{{SOAP}}}Envelope", "Expected SOAP 1.1 Envelope")
    return root


def validate_token_subject(token, expected):
    pieces = token.split(".")
    require(len(pieces) == 3 and all(pieces), "Invalid token structure")
    try:
        payload = pieces[1] + "=" * (-len(pieces[1]) % 4)
        claims = json.loads(base64.urlsafe_b64decode(payload).decode("utf-8"))
    except (ValueError, UnicodeError, json.JSONDecodeError):
        raise ValueError("Invalid token payload") from None
    require(isinstance(claims, dict) and claims.get("sub") == expected,
            "Unexpected token subject")


def provider_rows(response):
    root = phase_zero_validator().response_root(response, "Discover", ROWSET)
    rows = []
    for child in root:
        if child.tag == "{http://www.w3.org/2001/XMLSchema}schema":
            continue
        require(child.tag == f"{{{ROWSET}}}row", "Unexpected provider row")
        fields = {}
        for field in child:
            require(field.tag.startswith(f"{{{ROWSET}}}"), "Wrong provider field namespace")
            require(field.tag not in fields, "Duplicate provider field")
            fields[field.tag.removeprefix(f"{{{ROWSET}}}")] = (field.text or "").strip()
        require(fields, "Empty provider row")
        rows.append(fields)
    require(rows, "Missing provider rows")
    return rows


def validate_provider(response, operation):
    rows = provider_rows(response)
    if operation == "properties":
        required_fields = {
            "PropertyName", "PropertyDescription", "PropertyType",
            "PropertyAccessType", "IsRequired", "Value",
        }
        for row in rows:
            require(required_fields <= row.keys(), "Incomplete DISCOVER_PROPERTIES row")
            require(row["PropertyName"], "Blank provider property name")
            require(row["PropertyAccessType"] in {"Read", "Write", "ReadWrite"},
                    "Invalid provider property access")
            require(row["IsRequired"] in {"true", "false", "1", "0"},
                    "Invalid provider required flag")
        names = {row["PropertyName"] for row in rows}
        require({"AxisFormat", "Catalog", "Content", "DataSourceInfo", "Format"} <= names,
                "Missing required DISCOVER_PROPERTIES values")
        return
    require(operation == "types", "Unknown provider operation")
    required_fields = {"TYPE_NAME", "DATA_TYPE", "COLUMN_SIZE", "IS_NULLABLE", "BEST_MATCH"}
    require(len(rows) == 6, "Unexpected DBSCHEMA_PROVIDER_TYPES row count")
    for row in rows:
        require(required_fields <= row.keys(), "Incomplete DBSCHEMA_PROVIDER_TYPES row")
        require(row["TYPE_NAME"], "Blank provider type name")
        require(row["DATA_TYPE"].isascii() and row["DATA_TYPE"].isdecimal(),
                "Invalid provider data type")
        require(row["COLUMN_SIZE"].isascii() and row["COLUMN_SIZE"].isdecimal()
                and int(row["COLUMN_SIZE"]) > 0, "Invalid provider column size")
        require(row["IS_NULLABLE"] in {"true", "1"}, "Provider type must be nullable")
        require(row["BEST_MATCH"] in {"true", "1"}, "Provider type must be a best match")
    require(len({row["TYPE_NAME"] for row in rows}) == 6, "Duplicate provider type name")
    require(len({row["DATA_TYPE"] for row in rows}) == 6, "Duplicate provider data type")


def validate_discover(response, expected, subject):
    content = response.read_bytes() if isinstance(response, Path) else response.read()
    wanted = expected["subjects"][subject]
    members = {}
    for unique_name in wanted["members"]:
        caption = unique_name.removeprefix("[Product].[").removesuffix("]")
        members[unique_name] = {"caption": caption}
    phase_zero_validator().validate_discover(io.BytesIO(content), {
        "discover": {
            "members": members,
            "hierarchy": "[Product]",
            "level": "[Product].[Product]",
        }
    })
    root = phase_zero_validator().response_root(io.BytesIO(content), "Discover", ROWSET)
    ordinals = {}
    for row in root.findall(f"{{{ROWSET}}}row"):
        unique_name = row.findtext(f"{{{ROWSET}}}MEMBER_UNIQUE_NAME")
        ordinal = row.findtext(f"{{{ROWSET}}}MEMBER_ORDINAL")
        require(unique_name is not None and unique_name.strip(), "Missing member unique name")
        require(ordinal is not None and ordinal.isascii() and ordinal.isdecimal(),
                "Invalid member ordinal")
        require(unique_name not in ordinals, "Duplicate member ordinal row")
        ordinals[unique_name] = int(ordinal)
    require(set(ordinals) == set(members), "Member ordinal visibility mismatch")
    require(len(set(ordinals.values())) == len(ordinals), "Duplicate member ordinal")
    return dict(sorted(ordinals.items()))


def validate_execute(response, expected, subject):
    content = response.read_bytes() if isinstance(response, Path) else response.read()
    root = envelope(io.BytesIO(content))
    body = one(root, f"{{{SOAP}}}Body")
    faults = body.findall(f"{{{SOAP}}}Fault")
    if faults:
        fault = one(body, f"{{{SOAP}}}Fault")
        code = fault.findtext("faultcode") or "<missing>"
        text = fault.findtext("faultstring") or "<missing>"
        raise ValueError(f"Unexpected SOAP Fault {code}: {text}")
    execute_response = one(body, f"{{{XMLA}}}ExecuteResponse")
    returned = one(execute_response, f"{{{XMLA}}}return")
    require(len(returned) == 1, "Unexpected XMLA execute return")
    dataset = returned[0]
    expected_dataset_tags = {
        f"{{{XMLA}:mddataset}}{name}" for name in ("OlapInfo", "Axes", "CellData")
    }
    unexpected = [child.tag for child in dataset if child.tag not in expected_dataset_tags]
    require(not unexpected, f"Unexpected dataset elements: {unexpected}")
    wanted = expected["subjects"][subject]["cells"]
    require(wanted, "Subject has no expected catalog result")
    for cells in wanted.values():
        for value in cells.values():
            require(Decimal(value).is_finite(), "Invalid expected numeric value")
    phase_zero_validator().validate_execute(
        io.BytesIO(content), {"execute": {"cells": wanted}})


def validate_fault(response, kind):
    root = envelope(response)
    body = one(root, f"{{{SOAP}}}Body")
    fault = one(body, f"{{{SOAP}}}Fault")
    require(len(body) == 1, "Unexpected SOAP fault body")
    code = one(fault, "faultcode").text
    text = one(fault, "faultstring").text
    require(code is not None and code.strip() and text is not None and text.strip(),
            "Incomplete SOAP fault")
    expected_code, expected_text = FAULT_KINDS[kind]
    require(code.rsplit(":", 1)[-1] == expected_code, "Wrong SOAP fault code")
    require(text == expected_text, "Wrong SOAP fault category")


def validate_session_header(response):
    root = envelope(response)
    header = one(root, f"{{{SOAP}}}Header")
    sessions = header.findall(f"{{{XMLA}}}Session")
    require(len(header) == 1 and len(sessions) == 1, "Malformed session header")
    session_id = sessions[0].get("SessionId")
    require(session_id is not None and session_id.strip() == session_id and session_id,
            "Invalid session id")
    return session_id


def self_test():
    checks = 0
    response = None
    expected = {
        "subjects": {"A": {
            "sub": "subject",
            "members": ["[Product].[Widget]"],
            "cells": {
                "[Product].[All Products]": {
                    "[Measures].[Sales Amount]": "25.00", "[Measures].[Quantity]": "5"},
                "[Product].[Widget]": {
                    "[Measures].[Sales Amount]": "25.00", "[Measures].[Quantity]": "5"},
            },
        }, "C": {
            "sub": "subject-c",
            "members": ["[Product].[Widget]", "[Product].[Gadget]"],
            "cells": {},
        }}
    }

    class XmlSource:
        def __init__(self, content):
            self.content = content.encode("utf-8")
            self.position = 0

        def read(self, size=-1):
            if size < 0:
                size = len(self.content) - self.position
            result = self.content[self.position:self.position + size]
            self.position += len(result)
            return result

    def accept(function, content, *arguments):
        nonlocal checks
        function(XmlSource(content), *arguments)
        checks += 1

    def reject(function, content, *arguments):
        nonlocal checks
        try:
            function(XmlSource(content), *arguments)
        except (ValueError, ET.ParseError):
            checks += 1
        else:
            raise AssertionError("Invalid security response was accepted")

    def wrap(kind, namespace, content, header=""):
        return (f'<s:Envelope xmlns:s="{SOAP}">{header}<s:Body>'
                f'<{kind}Response xmlns="{XMLA}"><return><root xmlns="{namespace}">'
                f'{content}</root></return></{kind}Response></s:Body></s:Envelope>')

    def token(subject):
        payload = base64.urlsafe_b64encode(json.dumps({"sub": subject}).encode()).decode().rstrip("=")
        return "e30." + payload + ".signature"

    try:
        validate_token_subject(token("subject"), "subject")
        checks += 1
        for bad in ("bad", "e30.bad.signature", token("other")):
            try:
                validate_token_subject(bad, "subject")
            except ValueError:
                checks += 1
            else:
                raise AssertionError("Invalid token was accepted")

        property_rows = "".join(
            "<row><PropertyName>" + name + "</PropertyName>"
            "<PropertyDescription>description</PropertyDescription>"
            "<PropertyType>string</PropertyType><PropertyAccessType>ReadWrite</PropertyAccessType>"
            "<IsRequired>false</IsRequired><Value>value</Value></row>"
            for name in ("AxisFormat", "Catalog", "Content", "DataSourceInfo", "Format"))
        provider = wrap("Discover", ROWSET, property_rows)
        accept(validate_provider, provider, "properties")
        reject(validate_provider, wrap("Discover", ROWSET, ""), "properties")
        wrong_field = provider.replace("<PropertyName>", '<wrong:PropertyName xmlns:wrong="wrong">')
        wrong_field = wrong_field.replace("</PropertyName>", "</wrong:PropertyName>")
        reject(validate_provider, wrong_field, "properties")
        reject(validate_provider,
               provider.replace("</row>", "<PropertyName>y</PropertyName></row>", 1), "properties")
        type_rows = "".join(
            f"<row><TYPE_NAME>type-{number}</TYPE_NAME><DATA_TYPE>{number}</DATA_TYPE>"
            f"<COLUMN_SIZE>{number + 1}</COLUMN_SIZE><IS_NULLABLE>true</IS_NULLABLE>"
            "<BEST_MATCH>true</BEST_MATCH></row>" for number in range(1, 7))
        provider_types = wrap("Discover", ROWSET, type_rows)
        accept(validate_provider, provider_types, "types")
        reject(validate_provider, provider, "types")
        reject(validate_provider,
               provider_types.replace("<BEST_MATCH>true</BEST_MATCH>", "", 1), "types")

        row = ("<row><MEMBER_UNIQUE_NAME>[Product].[Widget]</MEMBER_UNIQUE_NAME>"
               "<MEMBER_CAPTION>Widget</MEMBER_CAPTION><HIERARCHY_UNIQUE_NAME>[Product]"
               "</HIERARCHY_UNIQUE_NAME><LEVEL_UNIQUE_NAME>[Product].[Product]"
               "</LEVEL_UNIQUE_NAME><MEMBER_ORDINAL>1</MEMBER_ORDINAL></row>")
        discover = wrap("Discover", ROWSET, row)
        accept(validate_discover, discover, expected, "A")
        gadget_row = row.replace("Widget", "Gadget").replace(
            "<MEMBER_ORDINAL>1", "<MEMBER_ORDINAL>2")
        accept(validate_discover, wrap("Discover", ROWSET, row + gadget_row), expected, "C")
        accept(validate_discover, wrap("Discover", ROWSET, gadget_row + row), expected, "C")
        reject(validate_discover, wrap("Discover", ROWSET, ""), expected, "A")
        reject(validate_discover, wrap("Discover", ROWSET, row + row), expected, "A")
        reject(validate_discover,
               discover.replace("Widget</MEMBER_CAPTION>", "Wrong</MEMBER_CAPTION>"), expected, "A")
        reject(validate_discover, discover.replace(ROWSET, "wrong"), expected, "A")

        axes = ('<Axes><Axis name="Axis1"><Tuples>'
                '<Tuple><Member><UName>[Product].[Widget]</UName></Member></Tuple>'
                '<Tuple><Member><UName>[Product].[All Products]</UName></Member></Tuple>'
                '</Tuples></Axis><Axis name="Axis0"><Tuples>'
                '<Tuple><Member><UName>[Measures].[Quantity]</UName></Member></Tuple>'
                '<Tuple><Member><UName>[Measures].[Sales Amount]</UName></Member></Tuple>'
                '</Tuples></Axis></Axes>')
        cells = ('<CellData><Cell CellOrdinal="0"><Value>5.0</Value></Cell>'
                 '<Cell CellOrdinal="1"><Value>25</Value></Cell>'
                 '<Cell CellOrdinal="2"><Value>5</Value></Cell>'
                 '<Cell CellOrdinal="3"><Value>25.00</Value></Cell></CellData>')
        execute = wrap("Execute", XMLA + ":mddataset", axes + cells)
        accept(validate_execute, execute, expected, "A")
        reject(validate_execute, execute.replace('CellOrdinal="3"', 'CellOrdinal="2"'), expected, "A")
        reject(validate_execute, execute.replace("25.00", "26"), expected, "A")
        reject(validate_execute, execute.replace("5.0", "NaN"), expected, "A")
        reject(validate_execute,
               execute.replace("</CellData>", '<Cell CellOrdinal="4"><Value>1</Value></Cell></CellData>'),
               expected, "A")
        reject(validate_execute, execute.replace(XMLA + ":mddataset", "wrong"), expected, "A")

        def fault(kind):
            code, text = FAULT_KINDS[kind]
            return (f'<s:Envelope xmlns:s="{SOAP}"><s:Body><s:Fault>'
                    f'<faultcode>s:{code}</faultcode><faultstring>{text}</faultstring>'
                    '</s:Fault></s:Body></s:Envelope>')

        for kind in FAULT_KINDS:
            accept(validate_fault, fault(kind), kind)
        reject(validate_fault, provider, "access-denied")
        reject(validate_fault,
               fault("bad-restrictions").replace("Client.00HSBB05", "Server.00HSBB05"),
               "bad-restrictions")

        session = (f'<s:Envelope xmlns:s="{SOAP}"><s:Header><Session xmlns="{XMLA}" '
                   'SessionId="session-1"/></s:Header><s:Body/></s:Envelope>')
        accept(lambda path: require(validate_session_header(path) == "session-1", "Wrong session"),
               session)
        reject(validate_session_header, session.replace('SessionId="session-1"', ""))
        reject(validate_session_header, session.replace("session-1", " session-1 "))
        reject(validate_session_header,
               session.replace("</s:Header>", '<Session xmlns="urn:schemas-microsoft-com:xml-analysis" SessionId="two"/></s:Header>'))
        reject(validate_session_header, session.replace(SOAP, "wrong"))
    finally:
        response = None
    print(f"self-test PASS ({checks} checks)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("self-test")
    token = commands.add_parser("token-sub")
    token.add_argument("token", type=Path)
    token.add_argument("expected")
    for name in ("provider", "fault", "session-header"):
        command = commands.add_parser(name)
        command.add_argument("response", type=Path)
        if name == "provider":
            command.add_argument("operation", choices=("properties", "types"))
        elif name == "fault":
            command.add_argument("kind", choices=tuple(FAULT_KINDS))
    for name in ("discover", "discover-ordinals", "execute"):
        command = commands.add_parser(name)
        command.add_argument("response", type=Path)
        command.add_argument("expected", type=Path)
        command.add_argument("subject", choices=("A", "B", "C", "D"))
    args = parser.parse_args()
    try:
        if args.command == "self-test":
            self_test()
        elif args.command == "token-sub":
            validate_token_subject(args.token.read_text(encoding="utf-8").strip(), args.expected)
            print("token-sub PASS")
        elif args.command == "provider":
            validate_provider(args.response, args.operation)
            print("provider PASS")
        elif args.command in ("discover", "discover-ordinals"):
            ordinals = validate_discover(
                args.response,
                json.loads(args.expected.read_text(encoding="utf-8")),
                args.subject)
            if args.command == "discover":
                print("discover PASS")
            else:
                print(json.dumps(ordinals, sort_keys=True, separators=(",", ":")))
        elif args.command == "execute":
            validate_execute(args.response, json.loads(args.expected.read_text(encoding="utf-8")), args.subject)
            print("execute PASS")
        elif args.command == "fault":
            validate_fault(args.response, args.kind)
            print("fault PASS")
        else:
            print(validate_session_header(args.response))
    except (ValueError, OSError, ET.ParseError, json.JSONDecodeError) as error:
        parser.exit(1, f"{args.command} failed ({type(error).__name__}): {error}\n")


if __name__ == "__main__":
    main()
