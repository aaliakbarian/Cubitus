package org.cubitus.server.xmla;

import java.util.*;
import java.util.function.Function;
import mondrian.xmla.SaxWriter;
import mondrian.xmla.XmlaRequest;
import mondrian.xmla.XmlaResponse;
import org.cubitus.server.model.*;

/** Filters inherited, query-authorized row events using public managed metadata. */
public final class ManagedPublicRowsets implements XmlaResponse {
    private final XmlaResponse response;
    private final SaxWriter writer;
    public ManagedPublicRowsets(XmlaResponse response, XmlaRequest request, Function<String, Optional<ManagedModel>> models) {
        this.response = response;
        this.writer = new Filter(response.getWriter(), request, models);
    }
    @Override public void error(Throwable failure) { response.error(failure); }
    @Override public SaxWriter getWriter() { return writer; }

    private static final class Filter implements SaxWriter {
        private final SaxWriter target; private final XmlaRequest request;
        private final Function<String, Optional<ManagedModel>> models;
        private final Map<String, Optional<ManagedModel>> cache = new HashMap<>();
        private Map<String, Object> row;
        Filter(SaxWriter target, XmlaRequest request, Function<String, Optional<ManagedModel>> models) {
            this.target = target; this.request = request; this.models = models;
        }
        public void startDocument() { target.startDocument(); }
        public void endDocument() { target.endDocument(); }
        public void startElement(String name) {
            if (row == null && name.equals("row")) { row = new LinkedHashMap<>(); return; }
            if (row != null) throw new IllegalStateException("Unexpected nested managed discovery row");
            target.startElement(name);
        }
        public void startElement(String name, Object... attrs) {
            if (attrs.length == 0) { startElement(name); return; }
            if (row != null) throw new IllegalStateException("Unexpected managed discovery row attribute");
            target.startElement(name, attrs);
        }
        public void endElement() {
            if (row != null) { emit(); row = null; } else target.endElement();
        }
        public void textElement(String name, Object value) {
            if (row != null) row.put(name, value); else target.textElement(name, value);
        }
        public void element(String name, Object... attrs) { target.element(name, attrs); }
        public void characters(String value) { target.characters(value); }
        public void startSequence(String name, String subName) { target.startSequence(name, subName); }
        public void endSequence() { target.endSequence(); }
        public void completeBeforeElement(String name) { target.completeBeforeElement(name); }
        public void verbatim(String value) { target.verbatim(value); }
        public void flush() { target.flush(); }
        private void emit() {
            String catalog = String.valueOf(row.get("CATALOG_NAME"));
            String cubeName = String.valueOf(row.get("CUBE_NAME"));
            ManagedModel model;
            try { model = cache.computeIfAbsent(catalog, models).orElse(null); }
            catch (RuntimeException failure) { throw new IllegalStateException("Managed discovery failed"); }
            if (model == null) return;
            if (!catalog.equals(model.database().name())) return;
            ManagedCube cube = model.cubes().stream().filter(c -> c.name().equals(cubeName)).findFirst().orElse(null);
            if (cube == null) return;
            switch (request.getRequestType()) {
            case "MDSCHEMA_CUBES" -> emitRow(row);
            case "MDSCHEMA_MEASURES" -> {
                String measureName = String.valueOf(row.get("MEASURE_NAME"));
                for (ManagedMeasureGroup group : cube.measureGroups()) {
                    if (group.measures().stream().noneMatch(m -> m.name().equals(measureName))
                        || !matches("MEASUREGROUP_NAME", group.name())) continue;
                    Map<String, Object> copy = new LinkedHashMap<>(row); copy.put("MEASUREGROUP_NAME", group.name());
                    emitRow(copy);
                }
            }
            case "MDSCHEMA_MEASUREGROUPS" -> {
                for (ManagedMeasureGroup group : cube.measureGroups()) {
                    if (!matches("MEASUREGROUP_NAME", group.name())) continue;
                    Map<String, Object> copy = new LinkedHashMap<>(row);
                    copy.put("MEASUREGROUP_NAME", group.name()); copy.put("MEASUREGROUP_CAPTION", group.name());
                    emitRow(copy);
                }
            }
            default -> throw new IllegalStateException("Unsupported managed rowset");
            }
        }
        private boolean matches(String key, String value) {
            Object restriction = request.getRestrictions().get(key);
            return restriction == null || restriction instanceof List<?> list && list.contains(value);
        }
        private void emitRow(Map<String, Object> values) {
            target.startElement("row"); values.forEach(target::textElement); target.endElement();
        }
    }
}
