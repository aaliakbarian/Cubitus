#!/usr/bin/env python3
"""Validate the deterministic Hello-World XMLA responses without dependencies."""

import argparse
import json
import os
from decimal import Decimal
from pathlib import Path
import tempfile
import xml.etree.ElementTree as ET


SOAP = "http://schemas.xmlsoap.org/soap/envelope/"
XMLA = "urn:schemas-microsoft-com:xml-analysis"
ROWSET = XMLA + ":rowset"
DATASET = XMLA + ":mddataset"


def validate_discover(response, expected):
    root = response_root(response, 'Discover', ROWSET)
    wanted = expected['discover']
    members = {}
    for row in root:
        if row.tag == '{http://www.w3.org/2001/XMLSchema}schema':
            continue  # SchemaData includes the rowset's inline XSD.
        require(row.tag == f'{{{ROWSET}}}row', 'Unexpected rowset element')
        fields = {}
        for field in row:
            require(field.tag.startswith(f'{{{ROWSET}}}'), 'Wrong row field namespace')
            require(field.tag not in fields, 'Duplicate row field')
            fields[field.tag] = field.text
        name = fields.get(f'{{{ROWSET}}}MEMBER_UNIQUE_NAME')
        require(name in wanted['members'] and name not in members, 'Unexpected or duplicate member')
        for field, value in (
                ('MEMBER_CAPTION', wanted['members'][name]['caption']),
                ('HIERARCHY_UNIQUE_NAME', wanted['hierarchy']),
                ('LEVEL_UNIQUE_NAME', wanted['level'])):
            require(fields.get(f'{{{ROWSET}}}{field}') == value, 'Wrong or missing member field')
        members[name] = fields
    require(set(members) == set(wanted['members']), 'Missing members')


def validate_execute(response, expected):
    root = response_root(response, 'Execute', DATASET)
    for child in root:
        require(child.tag in {f'{{{DATASET}}}{name}' for name in ('OlapInfo', 'Axes', 'CellData')},
                'Unexpected dataset element')
    axes = one(root, f'{{{DATASET}}}Axes')
    positions = {}
    wanted = expected['execute']['cells']
    for axis in axes:
        require(axis.tag == f'{{{DATASET}}}Axis', 'Unexpected axes element')
        name = axis.get('name')
        require(name in ('Axis0', 'Axis1', 'SlicerAxis') and name not in positions,
                'Unexpected or duplicate axis')
        tuples = one(axis, f'{{{DATASET}}}Tuples')
        require(len(axis) == 1, 'Unexpected axis structure')
        require(all(item.tag == f'{{{DATASET}}}Tuple' for item in tuples), 'Unexpected tuple element')
        if name == 'SlicerAxis':
            # This query has no WHERE clause and both cube hierarchies are on axes.
            require(len(tuples) == 1 and len(tuples[0]) == 0, 'Unexpected slicer tuple')
            positions[name] = []
            continue
        names = []
        for item in tuples:
            require(len(item) == 1 and item[0].tag == f'{{{DATASET}}}Member', 'Unexpected tuple')
            member_name = one(item[0], f'{{{DATASET}}}UName').text
            require(member_name and member_name not in names, 'Missing or duplicate tuple member')
            names.append(member_name)
        allowed = set(next(iter(wanted.values()))) if name == 'Axis0' else set(wanted)
        require(set(names) == allowed, 'Unexpected or missing tuple members')
        positions[name] = names
    require('Axis0' in positions and 'Axis1' in positions, 'Missing axes')
    cell_data = one(root, f'{{{DATASET}}}CellData')
    width = len(positions['Axis0'])
    count = width * len(positions['Axis1'])
    seen = set()
    for cell in cell_data:
        require(cell.tag == f'{{{DATASET}}}Cell', 'Unexpected cell element')
        raw = cell.get('CellOrdinal', '')
        require(raw.isascii() and raw.isdecimal(), 'Invalid cell ordinal')
        ordinal = int(raw)
        require(0 <= ordinal < count and ordinal not in seen, 'Out-of-range or duplicate cell ordinal')
        seen.add(ordinal)
        value = one(cell, f'{{{DATASET}}}Value')
        require(value.text and len(value) == 0, 'Missing cell value')
        try:
            number = Decimal(value.text)
        except ArithmeticError:
            raise ValueError('Invalid numeric value') from None
        product = positions['Axis1'][ordinal // width]
        measure = positions['Axis0'][ordinal % width]
        require(number.is_finite() and number == Decimal(wanted[product][measure]), 'Wrong numeric cell value')
    require(len(seen) == count, 'Missing cells')


def write_datasource(output):
    password = os.environ.get('HELLO_WORLD_DB_PASSWORD')
    require(password is not None and password.strip(), 'HELLO_WORLD_DB_PASSWORD must be nonblank')
    output = Path(output)
    repository = Path(__file__).resolve().parents[4]
    require(not output.resolve().is_relative_to(repository), 'Datasource output must be outside the repository')
    # Mondrian connection-property delimiters need quoting before XML escaping.
    if ';' in password or password[0] in "'\"" or password != password.strip():
        password = "'" + password.replace("'", "''") + "'"
    root = ET.Element('DataSources')
    source = ET.SubElement(root, 'DataSource')
    for name, value in (
            ('DataSourceName', 'HelloWorld'),
            ('DataSourceDescription', 'Cubitus Hello-World OLAP validation'),
            ('URL', 'http://localhost:8080/xmla'),
            ('DataSourceInfo', 'Provider=mondrian;Jdbc=jdbc:postgresql://postgres:5432/hello_world;'
             f'JdbcUser=cubitus_test;JdbcPassword={password};JdbcDrivers=org.postgresql.Driver'),
            ('ProviderName', 'Mondrian'), ('ProviderType', 'MDP'),
            ('AuthenticationMode', 'Unauthenticated')):
        ET.SubElement(source, name).text = value
    catalog = ET.SubElement(ET.SubElement(source, 'Catalogs'), 'Catalog', name='HelloWorld')
    ET.SubElement(catalog, 'Definition').text = 'file:/opt/cubitus/config/HelloWorld.xml'
    # Exclusive creation prevents overwriting or following an existing file.
    with os.fdopen(os.open(output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), 'wb') as destination:
        ET.ElementTree(root).write(destination, encoding='utf-8', xml_declaration=True)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def one(parent, tag):
    matches = parent.findall(tag)
    require(len(matches) == 1, 'Expected exactly one XML element')
    return matches[0]


def response_root(response, kind, namespace):
    try:
        envelope = ET.parse(response).getroot()
    except ET.ParseError:
        raise ValueError('Malformed XML') from None
    require(envelope.tag == f'{{{SOAP}}}Envelope', 'Expected SOAP 1.1 Envelope')
    require(next(envelope.iter(f'{{{SOAP}}}Fault'), None) is None, 'SOAP Fault')
    body = one(envelope, f'{{{SOAP}}}Body')
    require(len(body) == 1, 'Unexpected SOAP Body')
    result = one(body, f'{{{XMLA}}}{kind}Response')
    returned = one(result, f'{{{XMLA}}}return')
    require(len(result) == 1 and len(returned) == 1, 'Unexpected XMLA response structure')
    return one(returned, f'{{{namespace}}}root')


def self_test():
    """Catch faults, order-dependent mapping, incomplete data, and leaked secrets."""
    expected = {
        "discover": {"members": {
            "[Product].[Widget]": {"caption": "Widget"},
            "[Product].[Gadget]": {"caption": "Gadget"},
        }, "hierarchy": "[Product]", "level": "[Product].[Product]"},
        "execute": {"cells": {
            "[Product].[All Products]": {
                "[Measures].[Sales Amount]": "85.00", "[Measures].[Quantity]": "12"},
            "[Product].[Widget]": {
                "[Measures].[Sales Amount]": "25.00", "[Measures].[Quantity]": "5"},
            "[Product].[Gadget]": {
                "[Measures].[Sales Amount]": "60.00", "[Measures].[Quantity]": "7"},
        }},
    }
    checks = 0
    with tempfile.TemporaryDirectory(prefix="cubitus-xmla-self-test-") as directory:
        response = Path(directory) / "response.xml"

        def accept(validator, xml):
            nonlocal checks
            response.write_text(xml, encoding="utf-8")
            validator(response, expected)
            checks += 1

        def reject(validator, xml):
            nonlocal checks
            response.write_text(xml, encoding="utf-8")
            try:
                validator(response, expected)
            except ValueError:
                checks += 1
            else:
                raise AssertionError("Invalid XMLA response was accepted")

        def envelope(kind, namespace, content):
            return (f'<s:Envelope xmlns:s="{SOAP}"><s:Body>'
                    f'<{kind}Response xmlns="{XMLA}"><return>'
                    f'<root xmlns="{namespace}">{content}</root>'
                    f'</return></{kind}Response></s:Body></s:Envelope>')

        fault = (f'<s:Envelope xmlns:s="{SOAP}"><s:Body><s:Fault>'
                 '<faultcode>s:Server</faultcode><faultstring>failed</faultstring>'
                 '</s:Fault></s:Body></s:Envelope>')
        reject(validate_discover, fault)
        reject(validate_execute, fault)
        rows = []
        for member in ("Gadget", "Widget"):
            rows.append(
                f'<row><MEMBER_UNIQUE_NAME>[Product].[{member}]</MEMBER_UNIQUE_NAME>'
                f'<MEMBER_CAPTION>{member}</MEMBER_CAPTION>'
                '<HIERARCHY_UNIQUE_NAME>[Product]</HIERARCHY_UNIQUE_NAME>'
                '<LEVEL_UNIQUE_NAME>[Product].[Product]</LEVEL_UNIQUE_NAME></row>')
        discover = envelope("Discover", ROWSET, "".join(rows))
        accept(validate_discover, discover)
        for content in (rows[0], "".join(rows + [rows[0]]),
                        "".join(rows).replace("Widget", "Unknown"),
                        "".join(rows).replace("<MEMBER_CAPTION>Widget</MEMBER_CAPTION>", ""),
                        "".join(rows).replace("<MEMBER_CAPTION>Widget", "<MEMBER_CAPTION>Wrong"),
                        "".join(rows).replace("[Product].[Product]", "[Other]"),
                        "".join(rows).replace("<row>", '<row xmlns="wrong">'),
                        "".join(rows).replace("</row>", '<MEMBER_CAPTION>duplicate</MEMBER_CAPTION></row>')):
            reject(validate_discover, envelope("Discover", ROWSET, content))

        # Both axes are reordered; these literal values are hand-derived for
        # Quantity/Sales Amount by Gadget/All Products/Widget, Axis0 fastest.
        axes = '<Axes><Axis name="Axis0"><Tuples>'
        for measure in ("Quantity", "Sales Amount"):
            axes += (f'<Tuple><Member Hierarchy="[Measures]"><UName>'
                     f'[Measures].[{measure}]</UName></Member></Tuple>')
        axes += '</Tuples></Axis><Axis name="Axis1"><Tuples>'
        for product in ("Gadget", "All Products", "Widget"):
            axes += (f'<Tuple><Member Hierarchy="[Product]"><UName>'
                     f'[Product].[{product}]</UName></Member></Tuple>')
        axes += '</Tuples></Axis></Axes>'
        # Decimal equality must ignore numeric formatting and FmtValue.
        cells = [f'<Cell CellOrdinal="{ordinal}"><Value>{value}</Value>'
                 '<FmtValue>deliberately wrong</FmtValue></Cell>'
                 for ordinal, value in enumerate(("7.000", "6E1", "12.0", "85", "5", "25.000"))]

        def execute(axis_xml=axes, cell_xml=None):
            return envelope("Execute", DATASET, axis_xml + '<CellData>'
                            + "".join(cells if cell_xml is None else cell_xml) + '</CellData>')

        good_execute = execute()
        accept(validate_execute, good_execute)
        for broken_cells in (cells[:-1], cells + [cells[0]],
                             [cells[0].replace('"0"', '"6"')] + cells[1:],
                             [cells[0].replace('"0"', '"-1"')] + cells[1:],
                             [cells[0].replace('"0"', '"0.0"')] + cells[1:],
                             [cells[0].replace('CellOrdinal="0"', '')] + cells[1:],
                             [cells[0].replace("7.000", "8")] + cells[1:],
                             [cells[0].replace("7.000", "NaN")] + cells[1:],
                             [cells[0].replace("7.000", "Infinity")] + cells[1:],
                             [cells[0].replace("7.000", "invalid")] + cells[1:],
                             [cells[0].replace("<Value>7.000</Value>", "")] + cells[1:],
                             [cells[0].replace("<Value>7.000</Value>", "<Value />")] + cells[1:],
                             [cells[0].replace("</Cell>", "<Value>7</Value></Cell>")] + cells[1:]):
            reject(validate_execute, execute(cell_xml=broken_cells))
        for broken_axes in (axes.replace('name="Axis1"', 'name="Axis2"'),
                            axes.replace('[Product].[Widget]', '[Product].[Gadget]'),
                            axes.replace('[Measures].[Quantity]', '[Measures].[Unknown]'),
                            axes.replace('</Tuple>', '<Member><UName>extra</UName></Member></Tuple>'),
                            axes.replace('<UName>[Product].[Widget]</UName>', ''),
                            axes.replace('</Axes>', '<Axis name="Axis0"><Tuples /></Axis></Axes>'),
                            axes.replace('</Axes>', '<Axis name="SlicerAxis"><Tuples /></Axis></Axes>')):
            reject(validate_execute, execute(axis_xml=broken_axes))
        slicer = '<Axis name="SlicerAxis"><Tuples><Tuple /></Tuples></Axis>'
        accept(validate_execute, execute(axis_xml=axes.replace('</Axes>', slicer + '</Axes>')))
        reject(validate_execute, execute(axis_xml=axes.replace('</Axes>', slicer + slicer + '</Axes>')))
        for validator, good in ((validate_discover, discover), (validate_execute, good_execute)):
            for broken in (good.replace(SOAP, "wrong"), good.replace(XMLA + '"', 'wrong"'),
                           good.replace(':rowset', ':wrong').replace(':mddataset', ':wrong'),
                           good.replace('Response', 'WrongResponse'),
                           good.replace('<s:Body>', '<s:Header><s:Fault /></s:Header><s:Body>'),
                           good.replace('</s:Body>', '<s:Fault /></s:Body>'),
                           good.replace('</return>', '<root /></return>'), "<broken"):
                reject(validator, broken)

        output = Path(directory) / 'datasources.xml'
        old_password = os.environ.get('HELLO_WORLD_DB_PASSWORD')
        try:
            for blank in (None, '', '  \t'):
                if blank is None:
                    os.environ.pop('HELLO_WORLD_DB_PASSWORD', None)
                else:
                    os.environ['HELLO_WORLD_DB_PASSWORD'] = blank
                try:
                    write_datasource(output)
                except ValueError:
                    checks += 1
                else:
                    raise AssertionError('Blank password accepted')
                assert not output.exists()
            os.environ['HELLO_WORLD_DB_PASSWORD'] = 'self-test<&>"secret'
            write_datasource(output)
            datasource = ET.parse(output).getroot().find('DataSource')
            assert datasource.findtext('DataSourceName') == 'HelloWorld'
            assert datasource.findtext('DataSourceInfo') == (
                'Provider=mondrian;Jdbc=jdbc:postgresql://postgres:5432/hello_world;'
                'JdbcUser=cubitus_test;JdbcPassword=self-test<&>"secret;'
                'JdbcDrivers=org.postgresql.Driver')
            assert datasource.findtext('Catalogs/Catalog/Definition') == 'file:/opt/cubitus/config/HelloWorld.xml'
            checks += 1
            os.environ['HELLO_WORLD_DB_PASSWORD'] = "self-test; 'quoted' "
            quoted_output = Path(directory) / 'quoted-datasources.xml'
            write_datasource(quoted_output)
            info = ET.parse(quoted_output).findtext('DataSource/DataSourceInfo')
            assert "JdbcPassword='self-test; ''quoted'' ';JdbcDrivers=org.postgresql.Driver" in info
            checks += 1
        finally:
            if old_password is None:
                os.environ.pop('HELLO_WORLD_DB_PASSWORD', None)
            else:
                os.environ['HELLO_WORLD_DB_PASSWORD'] = old_password
    print(f'self-test PASS ({checks} checks)')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('self-test')
    commands.add_parser('write-datasource').add_argument('output', type=Path)
    for name in ('discover', 'execute'):
        command = commands.add_parser(name)
        command.add_argument('response', type=Path)
        command.add_argument('expected_json', type=Path)
    args = parser.parse_args()
    try:
        if args.command == 'self-test':
            self_test()
        elif args.command == 'write-datasource':
            write_datasource(args.output)
        else:
            expected = json.loads(args.expected_json.read_text(encoding='utf-8'))
            validator = validate_discover if args.command == 'discover' else validate_execute
            validator(args.response, expected)
            print(f'{args.command} PASS')
    except (ValueError, OSError, ET.ParseError) as error:
        # Never include response content or credential-bearing paths in errors.
        parser.exit(1, f'{args.command} failed ({type(error).__name__})\n')


if __name__ == '__main__':
    main()
