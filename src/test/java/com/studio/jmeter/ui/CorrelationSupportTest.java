package com.studio.jmeter.ui;

import com.studio.jmeter.compare.JmxScript;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import org.apache.jmeter.config.Argument;
import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.engine.util.CompoundVariable;
import org.apache.jmeter.extractor.BoundaryExtractor;
import org.apache.jmeter.extractor.RegexExtractor;
import org.apache.jmeter.extractor.json.jsonpath.JSONPostProcessor;
import org.apache.jmeter.gui.tree.JMeterTreeNode;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.testelement.TestElement;
import org.apache.jmeter.testelement.property.FunctionProperty;
import org.apache.jmeter.testelement.property.JMeterProperty;
import org.apache.jmeter.testelement.property.StringProperty;
import org.apache.jmeter.threads.JMeterContext;
import org.apache.jmeter.threads.JMeterContextService;
import org.apache.jmeter.threads.JMeterVariables;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CorrelationSupportTest {

    @Test
    void matchesRenamedSamplerInEnhancedScriptByEndpointAndPayload() throws Exception {
        JmxScript enhanced = JmxScript.fromFile(new File("sample/ecommerce-enhanced.jmx"));
        assertFalse(enhanced.samplers.isEmpty());

        SampleResult recorded = new SampleResult();
        // Deliberately give it the name of a DIFFERENT sampler to prove name does not override URL + body
        recorded.setSampleLabel(enhanced.samplers.get(enhanced.samplers.size() - 1).name);
        recorded.setSamplerData("POST https://api.shopdemo.local/api/v1/auth/login\n\nPOST data:\n{\"username\":\"alice\",\"password\":\"secret\"}\n\n[no cookies]");
        recorded.setRequestHeaders("Content-Type: application/json\nAccept: application/json");

        CorrelationSupport.SampleInfo info = CorrelationSupport.SampleInfo.from(recorded);
        JmxScript.SamplerDef match = CorrelationSupport.matchSamplerDef(info, enhanced.samplers);

        assertNotNull(match);
        assertEquals("POST Login", match.name);
    }

    @Test
    void picksFirstOccurrenceWhenSameApiAppearsTwice() throws Exception {
        JmxScript enhanced = JmxScript.fromFile(new File("sample/ecommerce-enhanced.jmx"));
        JmxScript.SamplerDef first = enhanced.samplers.get(0);
        // Simulate a duplicate of the first sampler with a different name later in the list
        List<JmxScript.SamplerDef> list = Arrays.asList(first, enhanced.samplers.get(1), first);

        SampleResult recorded = new SampleResult();
        recorded.setSampleLabel("DifferentRecordedName");
        recorded.setSamplerData("POST https://api.shopdemo.local/api/v1/auth/login\n\nPOST data:\n{\"username\":\"alice\",\"password\":\"secret\"}\n\n[no cookies]");

        CorrelationSupport.SampleInfo info = CorrelationSupport.SampleInfo.from(recorded);
        JmxScript.SamplerDef match = CorrelationSupport.matchSamplerDef(info, list);

        assertSame(first, match);
    }

    @Test
    void replaceOccurrenceUpdatesStringAndNestedArgumentProperties() throws Exception {
        TestElement el = new Arguments();
        JMeterProperty directProp = new StringProperty("REQUEST_DATA", "hello token123 world");
        el.setProperty(directProp);

        CorrelationSupport.Occurrence occ1 = new CorrelationSupport.Occurrence(null, "Dummy", "REQUEST_DATA", el, directProp);
        assertTrue(CorrelationSupport.replaceOccurrence(occ1, "token123", "${tok}"));
        assertEquals("hello ${tok} world", el.getPropertyAsString("REQUEST_DATA"));
        assertEquals("hello ${tok} world", occ1.currentValue());

        // Test nested Argument property
        Argument arg = new Argument("body", "{\"other\":\"${u}\",\"id\":\"abc999\"}");
        JMeterProperty argVal = arg.getProperty("Argument.value");
        CorrelationSupport.Occurrence occ2 = new CorrelationSupport.Occurrence(null, "HTTP", "Body", arg, argVal);
        assertTrue(CorrelationSupport.replaceOccurrence(occ2, "abc999", "${itemId}"));
        assertEquals("{\"other\":\"${u}\",\"id\":\"${itemId}\"}", arg.getValue());

        // Test FunctionProperty on TestElement (as created by JMeter when ${var} exists in a field)
        TestElement fnEl = new Arguments();
        CompoundVariable cv = new CompoundVariable();
        cv.setParameters("prefix ${existing} secret777");
        FunctionProperty fp = new FunctionProperty("REQUEST_DATA", cv);
        fnEl.setProperty(fp);
        CorrelationSupport.Occurrence occ3 = new CorrelationSupport.Occurrence(null, "Dummy", "REQUEST_DATA", fnEl, fp);
        assertTrue(CorrelationSupport.replaceOccurrence(occ3, "secret777", "${sec}"));
        assertEquals("prefix ${existing} ${sec}", fnEl.getPropertyAsString("REQUEST_DATA"));
        // Also verify calling currentValue() after replacing does not throw or return stale text
        assertEquals("prefix ${existing} ${sec}", occ3.currentValue());
    }

    @Test
    public void repairJsonStringsAndLocateNodeWithUnescapedHtmlQuotes() {
        String val = "Y29uZmlnX3ZhbF8x";
        String json = "{\"data\":{\"products\":{\"items\":[{\"pdp_badges\":\"<div class=\\\"pdpTopOfferIcon\\\" data-id=\"123\">hi</div>\",\"variants\":[{\"uid\":\"" + val + "\",\"label\":\"Silver\"}]}]}}}";
        int s = json.indexOf(val);
        int e = s + val.length();

        ExtractorDialog.RepairedJson rep = ExtractorDialog.repairJsonStrings(json, s, e);
        assertEquals(val, rep.text.substring(rep.s, rep.e));

        com.studio.jmeter.beautify.Json.Node node = ExtractorDialog.locateJsonNode(json, s, e);
        assertNotNull(node);
        assertEquals("uid", node.key);
        assertEquals("$.data.products.items[0].variants[0].uid", node.path);

        Object extracted = com.jayway.jsonpath.JsonPath.read(rep.text, node.path);
        assertEquals(val, extracted);
    }

    @Test
    void complexMalformedJsonVariantsResolveAndExtractCleanly() {
        String[][] cases = new String[][]{
            {"doubleSlashQuote", "{\"data\":{\"products\":{\"items\":[{\"pdp_badges\":\"[{\"icon\":\"<div class=\\\\\"pdpTopOfferIcon\\\\\"></div>\"}]\",\"uid\":\"UID_DOUBLE_SLASH\"}]}}}", "UID_DOUBLE_SLASH", "$.data.products.items[0].uid"},
            {"htmlColonComma", "{\"meta\":\"<div style=\\\"color: red\\\" title=\"hello\", data-x=\"a: b\">hi</div>\",\"token\":\"TOK_9988\"}", "TOK_9988", "$.token"},
            {"deepEmbeddedJson", "{\"data\":{\"products\":{\"items\":[{\"pdp_badges\":\"[{\"id\":1,\"name\":\"Badge\",\"icon\":\"<div class=\"pdp\"></div>\"}]\",\"uid\":\"DEEP_UID_1\"}]}}}", "DEEP_UID_1", "$.data.products.items[0].uid"},
            {"bomPrefix", "\uFEFF{\"session\":{\"id\":\"SESS_BOM_1\"}}", "SESS_BOM_1", "$.session.id"},
            {"xssiPrefix", ")]}',\n{\"session\":{\"id\":\"SESS_XSSI_1\"}}", "SESS_XSSI_1", "$.session.id"},
            {"trailingComma", "{\"items\":[{\"id\":\"TC_1\",},],}", "TC_1", "$.items[0].id"},
            {"unescapedNewline", "{\"html\":\"line1\nline2\",\"uid\":\"UID_NL\"}", "UID_NL", "$.uid"},
            {"brokenWindowsPath", "{\"dir\":\"C:\\prod\\app\",\"uid\":\"UID_WIN\"}", "UID_WIN", "$.uid"}
        };
        for (String[] c : cases) {
            String raw = c[1], tok = c[2], expectedPath = c[3];
            int s = raw.indexOf(tok), e = s + tok.length();
            ExtractorDialog.RepairedJson rep = ExtractorDialog.repairJsonStrings(raw, s, e);
            assertEquals(tok, rep.text.substring(rep.s, rep.e), "offset shift mismatch for " + c[0]);
            com.studio.jmeter.beautify.Json.Node node = ExtractorDialog.locateJsonNode(raw, s, e);
            assertNotNull(node, "null node for " + c[0]);
            assertEquals(expectedPath, node.path, "wrong path for " + c[0]);
            assertEquals(tok, com.jayway.jsonpath.JsonPath.read(rep.text, node.path), "JsonPath read failed for " + c[0]);
        }
    }

    @Test
    void realSampleJmxComplexJsonResponsesAndJMeterExtractors() throws Exception {
        if (GraphicsEnvironment.isHeadless()) return;
        int tested = 0;
        for (String jmxFile : new String[]{"sample/ecommerce-enhanced.jmx", "sample/test.jmx"}) {
            String jmxXml = new String(Files.readAllBytes(new File(jmxFile).toPath()), StandardCharsets.UTF_8);
            String json = extractLargestDummyResponse(jmxXml);
            if (json == null || json.length() <= 500_000) continue;
            tested++;

            String uidVal = jmxFile.contains("ecommerce") ? "Y29uZmlndXJhYmxlLzkzLzM5Mw==" : "Y29uZmlndXJhYmxlLzkzLzQ2Ng==";
            assertAllExtractorsWork(jmxFile + " uid", json, uidVal, uidVal, true, uidVal, uidVal);
            assertAllExtractorsWork(jmxFile + " uid quoted", json, "\"" + uidVal + "\"", "\"" + uidVal + "\"", true, uidVal, uidVal);
            assertAllExtractorsWork(jmxFile + " uid key only", json, "\"uid\": \"" + uidVal + "\"", "uid", true, uidVal, uidVal);
            if (jmxFile.contains("ecommerce")) {
                assertAllExtractorsWork(jmxFile + " url partial hash", json, "0dd0561c7b0cf141e19b8655ffdc7055", "0dd0561c7b0cf141e19b8655ffdc7055", false, null, "0dd0561c7b0cf141e19b8655ffdc7055");
                assertAllExtractorsWork(jmxFile + " escaped inner json", json, "screen-size", "screen-size", false, null, "screen-size");
            } else {
                assertAllExtractorsWork(jmxFile + " escaped inner json", json, "Available Now", "Available Now", false, null, "Available Now");
            }
        }
        assertTrue(tested > 0, "At least one sample JMX with a >500KB JSON RESPONSE_DATA must be tested");
    }

    @Test
    void specialJsonKeysArraysAndEscapedValuesWorkEndToEnd() throws Exception {
        if (GraphicsEnvironment.isHeadless()) return;
        String json = "{\"content-type\":\"app/json\",\"user.id\":\"U42\",\"@odata.etag\":\"W/\\\"123\\\"\",\"$id\":\"D99\","
                + "\"first name\":\"Alice\",\"a'b\":\"Q1\",\"café\":\"LATTE\",\"urlDollar\":\"https://x.com/p?a=1$2&k=v\","
                + "\"price($)\":-19.95,\"sci\":1.25e-4,\"flag\":true,\"matrix\":[[\"a1\",\"a2\"],[\"b1\",\"b2\"]]}";
        assertAllExtractorsWork("content-type", json, "app/json", "app/json", true, "app/json", "app/json");
        assertAllExtractorsWork("user.id", json, "U42", "U42", true, "U42", "U42");
        assertAllExtractorsWork("@odata.etag", json, "W/\\\"123\\\"", "W/\\\"123\\\"", true, "W/\"123\"", "W/\\\"123\\\"");
        assertAllExtractorsWork("$id", json, "D99", "D99", true, "D99", "D99");
        assertAllExtractorsWork("first name", json, "Alice", "Alice", true, "Alice", "Alice");
        assertAllExtractorsWork("a'b", json, "Q1", "Q1", true, "Q1", "Q1");
        assertAllExtractorsWork("unicode key", json, "LATTE", "LATTE", true, "LATTE", "LATTE");
        assertAllExtractorsWork("$ value", json, "https://x.com/p?a=1$2&k=v", "https://x.com/p?a=1$2&k=v", true, "https://x.com/p?a=1$2&k=v", "https://x.com/p?a=1$2&k=v");
        assertAllExtractorsWork("negative float", json, "-19.95", "-19.95", true, "-19.95", "-19.95");
        assertAllExtractorsWork("scientific float", json, "1.25e-4", "1.25e-4", true, "1.25E-4", "1.25e-4");
        assertAllExtractorsWork("boolean true", json, "true", "true", true, "true", "true");
        assertAllExtractorsWork("2d array item", json, "b2", "b2", true, "b2", "b2");
    }

    private static String extractLargestDummyResponse(String xml) throws Exception {
        javax.xml.parsers.DocumentBuilderFactory dbf = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        org.w3c.dom.Document doc = dbf.newDocumentBuilder().parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
        org.w3c.dom.NodeList nl = doc.getElementsByTagName("stringProp");
        String best = null;
        for (int i = 0; i < nl.getLength(); i++) {
            org.w3c.dom.Element el = (org.w3c.dom.Element) nl.item(i);
            if ("RESPONSE_DATA".equals(el.getAttribute("name"))) {
                String txt = el.getTextContent();
                if (txt != null && (best == null || txt.length() > best.length())) best = txt;
            }
        }
        return best;
    }

    @SuppressWarnings("unchecked")
    private static void assertAllExtractorsWork(String label, String json, String anchor, String selectToken,
            boolean checkJsonExact, String expectedJsonVal, String expectedRegexVal) throws Exception {
        int anchorPos = json.indexOf(anchor);
        assertTrue(anchorPos >= 0, label + " anchor missing");
        int s = json.indexOf(selectToken, anchorPos);
        assertTrue(s >= 0, label + " token missing");
        int e = s + selectToken.length();

        SampleResult sr = new SampleResult();
        sr.setResponseData(json, "UTF-8");
        sr.setSuccessful(true);

        JTextPane comp = new JTextPane();
        comp.setText(json);

        Constructor<ExtractorDialog> ctor = ExtractorDialog.class.getDeclaredConstructor(
                java.awt.Component.class, String.class, int.class, int.class, SampleResult.class,
                boolean.class, JMeterTreeNode.class, String.class);
        ctor.setAccessible(true);
        ExtractorDialog dlg = ctor.newInstance(comp, json, s, e, sr, false, null, null);
        try {
            Field typeF = ExtractorDialog.class.getDeclaredField("type"); typeF.setAccessible(true);
            Field exprF = ExtractorDialog.class.getDeclaredField("expr"); exprF.setAccessible(true);
            Field rightF = ExtractorDialog.class.getDeclaredField("right"); rightF.setAccessible(true);
            Method evalM = ExtractorDialog.class.getDeclaredMethod("evaluateMatches",
                    Class.forName("com.studio.jmeter.ui.ExtractorDialog$Type"), String.class);
            evalM.setAccessible(true);

            JComboBox<?> typeBox = (JComboBox<?>) typeF.get(dlg);
            JComboBox<?> exprBox = (JComboBox<?>) exprF.get(dlg);
            JTextField rightBox = (JTextField) rightF.get(dlg);

            Object[] types = typeBox.getSelectedItem().getClass().getEnumConstants();
            Object jsonType = types[0], regexType = types[1], boundaryType = types[3];

            // 1. JSON Extractor
            typeBox.setSelectedItem(jsonType);
            String jsonExpr = exprBox.getEditor().getItem().toString();
            List<String> dialogJson = (List<String>) evalM.invoke(dlg, jsonType, jsonExpr);
            assertFalse(dialogJson.isEmpty(), label + " dialog JSON empty for " + jsonExpr);
            String jmeterJson = runJMeterJsonExtractor(sr, jsonExpr);
            if (checkJsonExact) {
                assertEquals(expectedJsonVal, jmeterJson, label + " JMeter JSONPostProcessor mismatch");
            }

            // 2. Regex Extractor (dialog & JMeter ORO runtime)
            typeBox.setSelectedItem(regexType);
            String regexExpr = exprBox.getEditor().getItem().toString();
            List<String> dialogRegex = (List<String>) evalM.invoke(dlg, regexType, regexExpr);
            assertFalse(dialogRegex.isEmpty(), label + " dialog regex empty for " + regexExpr);
            String jmeterRegex = runJMeterRegexExtractor(sr, regexExpr);
            assertEquals(dialogRegex.get(0), jmeterRegex, label + " dialog vs JMeter Regex mismatch");
            if (expectedRegexVal != null) {
                assertEquals(expectedRegexVal, jmeterRegex, label + " JMeter Regex mismatch");
            }

            // 3. Boundary Extractor
            typeBox.setSelectedItem(boundaryType);
            String lb = exprBox.getEditor().getItem().toString();
            String rb = rightBox.getText();
            List<String> dialogBnd = (List<String>) evalM.invoke(dlg, boundaryType, lb);
            assertFalse(dialogBnd.isEmpty(), label + " dialog boundary empty");
            String jmeterBnd = runJMeterBoundaryExtractor(sr, lb, rb);
            assertEquals(dialogBnd.get(0), jmeterBnd, label + " dialog vs JMeter Boundary mismatch");
        } finally {
            dlg.dispose();
        }
    }

    private static String runJMeterJsonExtractor(SampleResult sr, String expr) {
        JMeterContext ctx = JMeterContextService.getContext();
        ctx.setPreviousResult(sr);
        ctx.setVariables(new JMeterVariables());
        JSONPostProcessor jp = new JSONPostProcessor();
        jp.setThreadContext(ctx);
        jp.setRefNames("v");
        jp.setJsonPathExpressions(expr);
        jp.setMatchNumbers("1");
        jp.setDefaultValues("NOT_FOUND");
        jp.process();
        return ctx.getVariables().get("v");
    }

    private static String runJMeterRegexExtractor(SampleResult sr, String regex) {
        JMeterContext ctx = JMeterContextService.getContext();
        ctx.setPreviousResult(sr);
        ctx.setVariables(new JMeterVariables());
        RegexExtractor rx = new RegexExtractor();
        rx.setThreadContext(ctx);
        rx.setUseField(RegexExtractor.USE_BODY);
        rx.setRefName("v");
        rx.setRegex(regex);
        rx.setTemplate("$1$");
        rx.setMatchNumber(1);
        rx.setDefaultValue("NOT_FOUND");
        rx.process();
        return ctx.getVariables().get("v");
    }

    private static String runJMeterBoundaryExtractor(SampleResult sr, String lb, String rb) {
        JMeterContext ctx = JMeterContextService.getContext();
        ctx.setPreviousResult(sr);
        ctx.setVariables(new JMeterVariables());
        BoundaryExtractor bx = new BoundaryExtractor();
        bx.setThreadContext(ctx);
        bx.setUseField(RegexExtractor.USE_BODY);
        bx.setRefName("v");
        bx.setLeftBoundary(lb);
        bx.setRightBoundary(rb);
        bx.setMatchNumber(1);
        bx.setDefaultValue("NOT_FOUND");
        bx.process();
        return ctx.getVariables().get("v");
    }
}
