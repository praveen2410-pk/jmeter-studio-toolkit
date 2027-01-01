package com.studio.jmeter.compare;

import com.studio.jmeter.compare.JmxCompare.ChangeKind;
import com.studio.jmeter.compare.JmxCompare.CompareResult;
import com.studio.jmeter.compare.JmxCompare.Options;
import com.studio.jmeter.compare.JmxCompare.SamplerDiff;
import com.studio.jmeter.compare.JmxCompare.Status;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class JmxCompareTest {

    @Test
    void comparesSampleEnhancedVsRecordedAndSkipsCorrelations(@TempDir File tmp) throws Exception {
        File enhancedFile = writeFixtureEnhanced(tmp);
        File recordedFile = writeFixtureRecorded(tmp);

        JmxScript enhanced = JmxScript.fromFile(enhancedFile);
        JmxScript recorded = JmxScript.fromFile(recordedFile);
        assertEquals(6, enhanced.samplers.size());
        assertEquals(8, recorded.samplers.size());

        CompareResult res = JmxCompare.compare(enhanced, recorded, new Options());
        assertEquals(3, res.addedApis);
        assertEquals(1, res.removedApis);
        assertEquals(1, res.modifiedApis);
        assertEquals(1, res.valueChangedApis);
        assertEquals(3, res.matchedApis);

        SamplerDiff login = findByRecordedName(res, "POST Login");
        assertNotNull(login);
        assertEquals(Status.MATCHED, login.status);
        assertTrue(login.additions.isEmpty());
        assertFalse(login.skippedCorrelations.isEmpty());

        SamplerDiff item = findByRecordedName(res, "GET Item Details");
        assertNotNull(item);
        assertEquals(Status.MATCHED, item.status);
        assertEquals("Path", item.skippedCorrelations.get(0).location);
        assertEquals("${itemId} <- 42", item.skippedCorrelations.get(0).enhancedValue + " <- " + item.skippedCorrelations.get(0).recordedValue);

        SamplerDiff userOrder = findByRecordedName(res, "GET User Order");
        assertNotNull(userOrder);
        assertEquals(Status.MATCHED, userOrder.status);

        SamplerDiff createOrder = findByRecordedName(res, "POST Create Order");
        assertNotNull(createOrder);
        assertEquals(Status.MODIFIED, createOrder.status);
        assertEquals(2, createOrder.additions.size());
        assertEquals(ChangeKind.ADDED_PATH_PARAM, createOrder.additions.get(0).kind);
        assertEquals("region", createOrder.additions.get(0).location);
        assertEquals("us-east", createOrder.additions.get(0).recordedValue);
        assertEquals(ChangeKind.ADDED_BODY_FIELD, createOrder.additions.get(1).kind);
        assertEquals("$.promoCode", createOrder.additions.get(1).location);
        assertEquals("SAVE10", createOrder.additions.get(1).recordedValue);
        assertTrue(createOrder.skippedCorrelations.size() >= 3);

        // Verify CSV export for new additions only
        File addCsv = new File(tmp, "additions.csv");
        res.exportCsv(addCsv, true);
        List<String> lines = Files.readAllLines(addCsv.toPath(), StandardCharsets.UTF_8);
        assertEquals(6, lines.size()); // header + 3 added APIs + region + $.promoCode
        String joined = String.join("\n", lines);
        assertTrue(joined.contains("/api/v2/recommendations/84920"));
        assertTrue(joined.contains("/api/v2/checkout/apply-coupon"));
        assertTrue(joined.contains("/api/v2/payments/methods"));
        assertTrue(joined.contains("$.promoCode"));
        assertFalse(joined.contains("REMOVED"));
        assertFalse(joined.contains("legacy-wishlist"));

        // Verify full diff CSV export includes removed API too
        File fullCsv = new File(tmp, "full.csv");
        res.exportCsv(fullCsv, false);
        String fullText = new String(Files.readAllBytes(fullCsv.toPath()), StandardCharsets.UTF_8);
        assertTrue(fullText.contains("REMOVED"));
        assertTrue(fullText.contains("legacy-wishlist"));
    }

    @Test
    void ignoresHardcodedValueDiffsWhenOptionDisabled(@TempDir File tmp) throws Exception {
        JmxScript enhanced = JmxScript.fromFile(writeFixtureEnhanced(tmp));
        JmxScript recorded = JmxScript.fromFile(writeFixtureRecorded(tmp));

        Options opts = new Options();
        opts.includeValueChanges = false;
        CompareResult res = JmxCompare.compare(enhanced, recorded, opts);

        assertEquals(0, res.valueChangedApis);
        assertEquals(4, res.matchedApis);
        SamplerDiff search = findByRecordedName(res, "GET Search Products");
        assertNotNull(search);
        assertEquals(Status.MATCHED, search.status);
    }

    @Test
    void autoCorrelatesNewApisAndInsertsJsonFieldsSafely(@TempDir File tmp) throws Exception {
        JmxScript enhanced = JmxScript.fromFile(writeFixtureEnhanced(tmp));
        JmxScript recorded = JmxScript.fromFile(writeFixtureRecorded(tmp));
        CompareResult res = JmxCompare.compare(enhanced, recorded, new Options());

        JmxMerger.CorrelationDictionary dict = JmxMerger.CorrelationDictionary.build(res, enhanced);
        List<String> log = new java.util.ArrayList<String>();

        assertEquals("${baseHost}", dict.apply("api.shopdemo.local", log));
        assertEquals("/api/v2/recommendations/${userId}", dict.apply("/api/v2/recommendations/84920", log));
        // Boundary check: 42 must NOT replace inside 84920
        assertEquals("/api/v2/items/8492042", dict.apply("/api/v2/items/8492042", null));

        String mergedBody = JmxMerger.insertJsonField(
                "{\"userId\":\"${userId}\",\"sessionId\":\"${sessionId}\",\"itemId\":\"${itemId}\"}",
                "$.promoCode",
                "SAVE10");
        assertEquals("{\"userId\":\"${userId}\",\"sessionId\":\"${sessionId}\",\"itemId\":\"${itemId}\",\"promoCode\":\"SAVE10\"}", mergedBody);

        assertEquals("/api/v1/orders?region=us-east", JmxMerger.appendQueryParam("/api/v1/orders", "region", "us-east"));
        assertEquals("/api/v1/orders?a=1&region=us-east", JmxMerger.appendQueryParam("/api/v1/orders?a=1", "region", "us-east"));
    }

    @Test
    void treatsFullUrlWithHostVariableAsIdenticalAndPairsByTransaction(@TempDir File tmp) throws Exception {
        String enhXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Enh\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG_UI\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"TX_01_Landing\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Landing_Config_Renamed\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">http://${host}/api/v1/test</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "  <TransactionController testname=\"TX_02_Checkout\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Checkout_Config\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${host}</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/test</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        String recXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Rec\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG_UI\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"TX_02_Checkout\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"/api/v1/test-2\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">https://test.com.qa/api/v1/test</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "  <TransactionController testname=\"TX_01_Landing\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"/api/v1/test-1\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">http://test.com.qa/api/v1/test</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        File f1 = new File(tmp, "enh.jmx");
        File f2 = new File(tmp, "rec.jmx");
        Files.write(f1.toPath(), enhXml.getBytes(StandardCharsets.UTF_8));
        Files.write(f2.toPath(), recXml.getBytes(StandardCharsets.UTF_8));

        JmxScript enh = JmxScript.fromFile(f1);
        JmxScript rec = JmxScript.fromFile(f2);
        CompareResult res = JmxCompare.compare(enh, rec, new Options());

        assertEquals(0, res.addedApis);
        assertEquals(0, res.removedApis);
        assertEquals(0, res.modifiedApis);
        assertEquals(0, res.valueChangedApis);
        assertEquals(2, res.matchedApis);
        // Paired by TransactionController name even though order was reversed and sampler names differed!
        assertEquals("TX_02_Checkout", res.diffs.get(0).transaction());
        assertEquals("TX_01_Landing", res.diffs.get(1).transaction());
        assertEquals("TG_UI", res.diffs.get(0).threadGroup());
    }

    @Test
    void handlesLargeScriptsQuickly(@TempDir File tmp) throws Exception {
        StringBuilder e = new StringBuilder("<jmeterTestPlan version=\"1.2\"><hashTree><TestPlan testname=\"E\"/><hashTree><ThreadGroup testname=\"TG\"/><hashTree>");
        StringBuilder r = new StringBuilder("<jmeterTestPlan version=\"1.2\"><hashTree><TestPlan testname=\"R\"/><hashTree><ThreadGroup testname=\"TG\"/><hashTree>");
        for (int i = 0; i < 1200; i++) {
            String tx = "TX_" + (i / 10);
            if (i % 10 == 0) {
                if (i > 0) { e.append("</hashTree>"); r.append("</hashTree>"); }
                e.append("<TransactionController testname=\"").append(tx).append("\"/><hashTree>");
                r.append("<TransactionController testname=\"").append(tx).append("\"/><hashTree>");
            }
            e.append("<HTTPSamplerProxy testname=\"S").append(i).append("\"><stringProp name=\"HTTPSampler.domain\">${host}</stringProp><stringProp name=\"HTTPSampler.path\">/api/v1/res/").append(i).append("/${id}</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp></HTTPSamplerProxy><hashTree/>");
            r.append("<HTTPSamplerProxy testname=\"R").append(i).append("\"><stringProp name=\"HTTPSampler.domain\">app.qa.local</stringProp><stringProp name=\"HTTPSampler.path\">/api/v1/res/").append(i).append("/9981</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp></HTTPSamplerProxy><hashTree/>");
        }
        e.append("</hashTree></hashTree></hashTree></hashTree></jmeterTestPlan>");
        r.append("</hashTree></hashTree></hashTree></hashTree></jmeterTestPlan>");

        File f1 = new File(tmp, "big_enh.jmx");
        File f2 = new File(tmp, "big_rec.jmx");
        Files.write(f1.toPath(), e.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(f2.toPath(), r.toString().getBytes(StandardCharsets.UTF_8));

        long t0 = System.currentTimeMillis();
        CompareResult res = JmxCompare.compare(JmxScript.fromFile(f1), JmxScript.fromFile(f2), new Options());
        long elapsed = System.currentTimeMillis() - t0;

        assertEquals(1200, res.matchedApis);
        assertEquals(0, res.addedApis);
        assertTrue(elapsed < 3000, "Large 1200-sampler comparison took " + elapsed + "ms");
    }

    @Test
    void detectsDuplicateCallsInsideSameTransactionVsNewApiInOtherTransaction(@TempDir File tmp) throws Exception {
        String enhXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Enh\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG_UI\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"TX_Cart\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"GET Cart\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${host}</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/cart</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        String recXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Rec\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG_UI\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"TX_Cart\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"GET Cart #1\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">shop.qa.local</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/cart</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GET Cart #2\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">shop.qa.local</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/cart</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "  <TransactionController testname=\"TX_Payment\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"GET Cart In Pay\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">shop.qa.local</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/cart</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        File f1 = new File(tmp, "dup_enh.jmx");
        File f2 = new File(tmp, "dup_rec.jmx");
        Files.write(f1.toPath(), enhXml.getBytes(StandardCharsets.UTF_8));
        Files.write(f2.toPath(), recXml.getBytes(StandardCharsets.UTF_8));

        CompareResult res = JmxCompare.compare(JmxScript.fromFile(f1), JmxScript.fromFile(f2), new Options());
        assertEquals(1, res.matchedApis);
        assertEquals(1, res.duplicateApis);
        assertEquals(1, res.addedApis);
        assertEquals(Status.MATCHED, res.diffs.get(0).status);
        assertEquals(Status.DUPLICATE, res.diffs.get(1).status);
        assertEquals(Status.ADDED, res.diffs.get(2).status);

        // Additions-only CSV should include TX_Payment's ADDED call, not TX_Cart's pure DUPLICATE call
        File csv = new File(tmp, "dup_add.csv");
        res.exportCsv(csv, true);
        List<String> lines = Files.readAllLines(csv.toPath(), StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        assertTrue(lines.get(1).contains("TX_Payment"));
    }

    private static File writeFixtureEnhanced(File tmp) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan guiclass=\"TestPlanGui\" testclass=\"TestPlan\" testname=\"E-Commerce Enhanced Plan\" enabled=\"true\">\n"
                + "  <elementProp name=\"TestPlan.user_defined_variables\" elementType=\"Arguments\">\n"
                + "    <collectionProp name=\"Arguments.arguments\">\n"
                + "      <elementProp name=\"baseHost\" elementType=\"Argument\"><stringProp name=\"Argument.name\">baseHost</stringProp><stringProp name=\"Argument.value\">api.shopdemo.local</stringProp></elementProp>\n"
                + "      <elementProp name=\"env\" elementType=\"Argument\"><stringProp name=\"Argument.name\">env</stringProp><stringProp name=\"Argument.value\">staging</stringProp></elementProp>\n"
                + "    </collectionProp>\n"
                + "  </elementProp>\n"
                + "</TestPlan><hashTree>\n"
                + "<ThreadGroup testname=\"TG_Checkout_Flow\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"01_Auth\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"POST Login\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${baseHost}</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/auth/login</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"username\":\"${username}\",\"password\":\"${password}\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "  <TransactionController testname=\"02_Catalog_Search\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"GET Search Products\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${baseHost}</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/products/search</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">false</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"q\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">q</stringProp><stringProp name=\"Argument.value\">${searchTerm}</stringProp></elementProp>\n"
                + "        <elementProp name=\"sort\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">sort</stringProp><stringProp name=\"Argument.value\">relevance</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GET Item Details\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${baseHost}</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/item-${itemId}.json</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "  <TransactionController testname=\"03_Order_Management\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"POST Create Order\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${baseHost}</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/orders</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"userId\":\"${userId}\",\"sessionId\":\"${sessionId}\",\"itemId\":\"${itemId}\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GET User Order\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${baseHost}</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/users/${userId}/orders/${orderId}</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">false</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"token\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">token</stringProp><stringProp name=\"Argument.value\">${authToken}</stringProp></elementProp>\n"
                + "        <elementProp name=\"env\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">env</stringProp><stringProp name=\"Argument.value\">${env}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"DELETE Legacy Wishlist\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${baseHost}</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/legacy-wishlist/${itemId}</stringProp><stringProp name=\"HTTPSampler.method\">DELETE</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";
        File f = new File(tmp, "fixture-enhanced.jmx");
        Files.write(f.toPath(), xml.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private static File writeFixtureRecorded(File tmp) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"E-Commerce Newly Recorded Plan\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"Recorded Thread Group\" enabled=\"true\"/><hashTree>\n"
                + "  <RecordingController testname=\"Recording Controller\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"POST Login\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.shopdemo.local</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/auth/login</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"username\":\"priya.qa@example.com\",\"password\":\"Secret123!\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GET Search Products\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.shopdemo.local</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/products/search</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">false</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"q\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">q</stringProp><stringProp name=\"Argument.value\">laptop</stringProp></elementProp>\n"
                + "        <elementProp name=\"sort\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">sort</stringProp><stringProp name=\"Argument.value\">price_asc</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GET Item Details\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.shopdemo.local</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/item-42.json</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GET Personalized Recommendations\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.shopdemo.local</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v2/recommendations/84920</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">false</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"limit\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">limit</stringProp><stringProp name=\"Argument.value\">10</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"POST Apply Coupon\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.shopdemo.local</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v2/checkout/apply-coupon</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"couponCode\":\"SAVE10\",\"cartId\":\"CRT-771\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"POST Create Order\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.shopdemo.local</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/orders?region=us-east</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"userId\":\"84920\",\"sessionId\":\"sess-raw-9981\",\"itemId\":\"42\",\"promoCode\":\"SAVE10\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GET User Order\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.shopdemo.local</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/users/84920/orders/ORD-991</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">false</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"token\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">token</stringProp><stringProp name=\"Argument.value\">eyJhbGciOiJIUzI1NiJ9.rawtoken</stringProp></elementProp>\n"
                + "        <elementProp name=\"env\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.name\">env</stringProp><stringProp name=\"Argument.value\">staging</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GET Payment Methods\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.shopdemo.local</stringProp><stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v2/payments/methods</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";
        File f = new File(tmp, "fixture-recorded.jmx");
        Files.write(f.toPath(), xml.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private static SamplerDiff findByRecordedName(CompareResult res, String name) {
        for (SamplerDiff sd : res.diffs) {
            if (sd.recorded != null && name.equals(sd.recorded.name)) return sd;
        }
        return null;
    }

    @Test
    void buildsHighlightedDiffAndAppliesSelectedS2SectionsToS1(@TempDir File tmp) throws Exception {
        JmxScript enhanced = JmxScript.fromFile(writeFixtureEnhanced(tmp));
        JmxScript recorded = JmxScript.fromFile(writeFixtureRecorded(tmp));
        CompareResult res = JmxCompare.compare(enhanced, recorded, new Options());

        // 1. NEW sampler highlight
        SamplerDiff added = findByRecordedName(res, "POST Apply Coupon");
        if (added == null) {
            for (SamplerDiff sd : res.diffs) {
                if (sd.status == Status.ADDED) { added = sd; break; }
            }
        }
        assertNotNull(added);
        JmxDiffBuilder.PairDiff newPair = JmxDiffBuilder.buildDiff(null, added.recorded, new Options());
        assertTrue(newPair.isNewSampler);
        assertEquals("New Sampler", newPair.badgeSummary());
        assertTrue(newPair.rows.stream().anyMatch(r -> r.rightHighlight == JmxDiffBuilder.LineHighlight.ADDED));

        // 2. MODIFIED sampler highlights Params + Body, keeps correlated vars tagged
        SamplerDiff createOrder = findByRecordedName(res, "POST Create Order");
        assertNotNull(createOrder);
        JmxDiffBuilder.PairDiff modPair = JmxDiffBuilder.buildDiff(createOrder.enhanced, createOrder.recorded, new Options());
        assertFalse(modPair.isNewSampler);
        assertTrue(modPair.paramsChanged);
        assertTrue(modPair.bodyChanged);
        assertTrue(modPair.rows.stream().anyMatch(r -> r.rightHighlight == JmxDiffBuilder.LineHighlight.ADDED));

        // 3. Apply S2 URL/Body sections directly to an S1 TestElement with auto-correlation
        org.apache.jmeter.testelement.TestElement target = new org.apache.jmeter.config.ConfigTestElement();
        target.setName("POST Create Order");
        JmxMerger.ApplyOptions applyOpts = new JmxMerger.ApplyOptions();
        applyOpts.applyUrl = true;
        applyOpts.applyParams = false;
        applyOpts.applyHeaders = false;
        applyOpts.applyBody = true;
        JmxMerger.CorrelationDictionary dict = JmxMerger.CorrelationDictionary.build(res, enhanced);
        JmxMerger.MergeReport report = new JmxMerger.MergeReport();
        int changed = JmxMerger.applySamplerSectionsToElement(target, null, createOrder.recorded, applyOpts, dict, report);
        assertEquals(2, changed);
        assertEquals("${baseHost}", target.getPropertyAsString("HTTPSampler.domain"));
        org.apache.jmeter.config.Arguments args = (org.apache.jmeter.config.Arguments)
                ((org.apache.jmeter.testelement.property.TestElementProperty) target.getProperty("HTTPsampler.Arguments")).getElement();
        assertTrue(args.getArgument(0).getValue().contains("SAVE10"));
        assertTrue(args.getArgument(0).getValue().contains("${userId}"));
        assertTrue(newPair.rows.stream().noneMatch(r -> r.leftText.contains("S1") || r.rightText.contains("S2")));
    }

    @Test
    void exportsCleanThreadTransactionActionDetailsCsvAcrossMethodPathPayloadAndHeader(@TempDir File tmp) throws Exception {
        String baseXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Base\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG_Main\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"01_Checkout\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Submit Order\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.example.com</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/checkout</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"amount\":100,\"oldField\":\"x\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree>\n"
                + "      <HeaderManager testname=\"Headers\" enabled=\"true\"><collectionProp name=\"HeaderManager.headers\">\n"
                + "        <elementProp name=\"X-Old\" elementType=\"Header\"><stringProp name=\"Header.name\">X-Old</stringProp><stringProp name=\"Header.value\">1</stringProp></elementProp>\n"
                + "        <elementProp name=\"X-Api\" elementType=\"Header\"><stringProp name=\"Header.name\">X-Api</stringProp><stringProp name=\"Header.value\">v1</stringProp></elementProp>\n"
                + "      </collectionProp></HeaderManager><hashTree/>\n"
                + "    </hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Old Legacy Call\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/legacy</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">DELETE</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "  <TransactionController testname=\"02_Other\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Unrelated\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/other</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        String cmpXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Compare\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG_Main\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"01_Checkout\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Submit Order\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.example.com</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v2/checkout</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"amount\":200,\"newField\":\"y\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree>\n"
                + "      <HeaderManager testname=\"Headers\" enabled=\"true\"><collectionProp name=\"HeaderManager.headers\">\n"
                + "        <elementProp name=\"X-New\" elementType=\"Header\"><stringProp name=\"Header.name\">X-New</stringProp><stringProp name=\"Header.value\">2</stringProp></elementProp>\n"
                + "        <elementProp name=\"X-Api\" elementType=\"Header\"><stringProp name=\"Header.name\">X-Api</stringProp><stringProp name=\"Header.value\">v2</stringProp></elementProp>\n"
                + "      </collectionProp></HeaderManager><hashTree/>\n"
                + "    </hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"New Coupon Check\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v2/coupon</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        File f1 = new File(tmp, "b.jmx");
        File f2 = new File(tmp, "c.jmx");
        Files.write(f1.toPath(), baseXml.getBytes(StandardCharsets.UTF_8));
        Files.write(f2.toPath(), cmpXml.getBytes(StandardCharsets.UTF_8));

        JmxScript baseSub = JmxScript.fromFile(f1).subset("TG_Main", "01_Checkout");
        JmxScript cmpSub = JmxScript.fromFile(f2).subset("TG_Main", "01_Checkout");
        assertEquals(2, baseSub.samplers.size());
        assertEquals(2, cmpSub.samplers.size());

        Options opts = new Options();
        opts.matchByNameWhenUnmatched = true;
        CompareResult scoped = JmxCompare.compare(baseSub, cmpSub, opts);

        File csv = new File(tmp, "changes.csv");
        scoped.exportChangesCsv(csv);
        List<String> lines = Files.readAllLines(csv.toPath(), StandardCharsets.UTF_8);
        assertEquals("\"Thread Name,Transaction Name,Action,Details\"".replace("\"", ""), lines.get(0));
        String body = String.join("\n", lines);
        assertTrue(body.contains("\"remove\""), "Should report remove action");
        assertTrue(body.contains("\"add\""), "Should report add action");
        assertTrue(body.contains("\"changes\""), "Should report changes action");
        assertTrue(body.contains("Method changed: GET -> POST"), "Should report Method change");
        assertTrue(body.contains("Path changed: /api/v1/checkout -> /api/v2/checkout"), "Should report Path change");
        assertTrue(body.contains("Removed header 'X-Old'"), "Should report removed header");
        assertTrue(body.contains("Added header 'X-New'"), "Should report added header");
        assertTrue(body.contains("Header 'X-Api' changed: v1 -> v2"), "Should report changed header");
        assertTrue(body.contains("Removed payload '$.oldField'"), "Should report removed payload param");
        assertTrue(body.contains("Added payload '$.newField'"), "Should report added payload param");
        assertTrue(body.contains("Removed sampler 'Old Legacy Call'"), "Should report removed sampler");
        assertTrue(body.contains("Added new API 'New Coupon Check'"), "Should report added API");
    }

    @Test
    void separatesDuplicateThreadGroupsAndAvoidsFalseNameMatches(@TempDir File tmp) throws Exception {
        String baseXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Base\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"Thread Group\" enabled=\"true\"/><hashTree>\n"
                + "  <HTTPSamplerProxy testname=\"HTTP Request\" enabled=\"true\">\n"
                + "    <stringProp name=\"HTTPSampler.path\">/api/v1/direct</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "  </HTTPSamplerProxy><hashTree/>\n"
                + "  <TransactionController testname=\"01_Pay\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"HTTP Request\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/old-only</stringProp><stringProp name=\"HTTPSampler.method\">DELETE</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree>\n"
                + "<ThreadGroup testname=\"Thread Group\" enabled=\"true\"/><hashTree>\n"
                + "  <HTTPSamplerProxy testname=\"Old_Users_Name\" enabled=\"true\">\n"
                + "    <stringProp name=\"HTTPSampler.path\">/api/v1/users</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "  </HTTPSamplerProxy><hashTree/>\n"
                + "</hashTree>\n"
                + "</hashTree></hashTree></jmeterTestPlan>";

        String cmpXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Compare\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"Thread Group\" enabled=\"true\"/><hashTree>\n"
                + "  <HTTPSamplerProxy testname=\"Rec_Users_1\" enabled=\"true\">\n"
                + "    <stringProp name=\"HTTPSampler.path\">/api/v1/users</stringProp><stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "  </HTTPSamplerProxy><hashTree/>\n"
                + "  <TransactionController testname=\"01_Pay\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"HTTP Request\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v2/coupon-new</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        File fb = new File(tmp, "dup-base.jmx");
        File fc = new File(tmp, "dup-cmp.jmx");
        Files.write(fb.toPath(), baseXml.getBytes(StandardCharsets.UTF_8));
        Files.write(fc.toPath(), cmpXml.getBytes(StandardCharsets.UTF_8));

        JmxScript baseScript = JmxScript.fromFile(fb);
        assertEquals(2, baseScript.threadGroupFilters.size());
        assertEquals("Thread Group (#1)", baseScript.threadGroupFilters.get(0));
        assertEquals("Thread Group (#2)", baseScript.threadGroupFilters.get(1));
        assertEquals(2, baseScript.subset("Thread Group (#1)", "All Transactions").samplers.size());
        assertEquals(1, baseScript.subset("Thread Group (#2)", "All Transactions").samplers.size());

        // Under TG #1 / 01_Pay: DELETE /api/v1/old-only vs POST /api/v2/coupon-new BOTH named "HTTP Request" -> must NOT false-match!
        JmxScript cmpScript = JmxScript.fromFile(fc);
        Options opts = new Options();
        opts.matchByNameWhenUnmatched = true;
        CompareResult noFalse = JmxCompare.compare(
                baseScript.subset("Thread Group (#1)", "01_Pay"),
                cmpScript.subset("Thread Group", "01_Pay"),
                opts);
        assertEquals(1, noFalse.removedApis);
        assertEquals(1, noFalse.addedApis);
        assertEquals(0, noFalse.modifiedApis + noFalse.valueChangedApis);

        // Under TG #2: "Old_Users_Name" GET /api/v1/users vs "Rec_Users_1" GET /api/v1/users -> matches cleanly despite different names!
        CompareResult renamedMatch = JmxCompare.compare(
                baseScript.subset("Thread Group (#2)", "All Transactions"),
                cmpScript.subset("Thread Group", "All Transactions"),
                opts);
        assertTrue(renamedMatch.diffs.stream().anyMatch(d -> d.status == Status.MATCHED
                && d.enhanced != null && "Old_Users_Name".equals(d.enhanced.name)
                && d.recorded != null && "Rec_Users_1".equals(d.recorded.name)));
    }

    @Test
    void loadsAllSameNamedThreadGroupsIncludingDummySamplersOutsideTransactions(@TempDir File tmp) throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Plan\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"Thread Group\" enabled=\"true\"/><hashTree>\n"
                + "  <kg.apc.jmeter.samplers.DummySampler testname=\"jp@gc - Dummy Sampler1\" enabled=\"true\">\n"
                + "    <stringProp name=\"REQUEST_DATA\">hello</stringProp><stringProp name=\"URL\"></stringProp>\n"
                + "  </kg.apc.jmeter.samplers.DummySampler><hashTree/>\n"
                + "  <kg.apc.jmeter.samplers.DummySampler testname=\"jp@gc - Dummy Sampler2\" enabled=\"true\">\n"
                + "    <stringProp name=\"REQUEST_DATA\">world</stringProp><stringProp name=\"URL\"></stringProp>\n"
                + "  </kg.apc.jmeter.samplers.DummySampler><hashTree/>\n"
                + "</hashTree>\n"
                + "<ThreadGroup testname=\"Thread Group\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"01_Auth\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"POST Login\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/login</stringProp><stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree>\n"
                + "</hashTree></hashTree></jmeterTestPlan>";
        File f = new File(tmp, "dummy-dup.jmx");
        Files.write(f.toPath(), xml.getBytes(StandardCharsets.UTF_8));

        JmxScript s = JmxScript.fromFile(f);
        assertEquals(2, s.threadGroupFilters.size());
        assertEquals("Thread Group (#1)", s.threadGroupFilters.get(0));
        assertEquals("Thread Group (#2)", s.threadGroupFilters.get(1));
        assertEquals(2, s.subset("Thread Group (#1)", "All Transactions").samplers.size());
        assertTrue(s.transactionsForThreadGroup("Thread Group (#1)").isEmpty());
        assertEquals(1, s.subset("Thread Group (#2)", "01_Auth").samplers.size());
        assertEquals(java.util.Collections.singletonList("01_Auth"), s.transactionsForThreadGroup("Thread Group (#2)"));
    }

    @Test
    void ignoresPathVariablesAndVariableValuesInJsonXmlGraphQlPayloads(@TempDir File tmp) throws Exception {
        String baseXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Base\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"TX\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Login Mobile\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.domain\">${host}</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/change/login/v1/${mobile}/api</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"user\":\"${userVar}\",\"env\":\"qa\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"XML Order\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/xml-order</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">&lt;order&gt;&lt;id&gt;${orderId}&lt;/id&gt;&lt;env&gt;qa&lt;/env&gt;&lt;/order&gt;</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GraphQL User\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/graphql</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"query\":\"query { user(id: \\\"${uid}\\\") { name } }\",\"variables\":{\"id\":\"${uid}\"}}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        String cmpXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Compare\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"TX\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Login Mobile\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.protocol\">https</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.domain\">api.example.com</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.path\">/change/login/v1/72196334/api</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"user\":\"priya\",\"env\":\"prod\",\"promo\":\"SAVE10\"}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"XML Order\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/xml-order</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">&lt;order&gt;&lt;id&gt;9981&lt;/id&gt;&lt;env&gt;prod&lt;/env&gt;&lt;extra&gt;yes&lt;/extra&gt;&lt;/order&gt;</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"GraphQL User\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/graphql</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "      <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "      <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "        <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">{\"query\":\"query { user(id: \\\"42\\\") { name } }\",\"variables\":{\"id\":\"42\"}}</stringProp></elementProp>\n"
                + "      </collectionProp></elementProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        File fb = new File(tmp, "v-base.jmx");
        File fc = new File(tmp, "v-cmp.jmx");
        Files.write(fb.toPath(), baseXml.getBytes(StandardCharsets.UTF_8));
        Files.write(fc.toPath(), cmpXml.getBytes(StandardCharsets.UTF_8));

        Options opts = new Options();
        CompareResult res = JmxCompare.compare(JmxScript.fromFile(fb), JmxScript.fromFile(fc), opts);

        // 1. Login Mobile: path variable matched, JSON ${userVar} stays NORMAL, promo ADDED, env CHANGED
        SamplerDiff login = findByRecordedName(res, "Login Mobile");
        assertNotNull(login);
        assertEquals(Status.MODIFIED, login.status);
        assertTrue(login.valueChanges.stream().noneMatch(c -> "Path".equals(c.location) || c.location.contains("user")));
        JmxDiffBuilder.PairDiff loginUi = JmxDiffBuilder.buildDiff(login.enhanced, login.recorded, opts);
        assertFalse(loginUi.urlChanged, "Variable path /change/login/v1/${mobile}/api vs /change/login/v1/72196334/api must match cleanly");
        assertTrue(loginUi.rows.stream().noneMatch(r -> r.leftHighlight == JmxDiffBuilder.LineHighlight.CORRELATED));
        assertTrue(loginUi.rows.stream().anyMatch(r -> r.leftText.contains("\"user\"") && r.leftHighlight == JmxDiffBuilder.LineHighlight.NORMAL));
        assertTrue(loginUi.rows.stream().anyMatch(r -> r.leftText.contains("\"env\"") && r.leftHighlight == JmxDiffBuilder.LineHighlight.CHANGED));
        assertTrue(loginUi.rows.stream().anyMatch(r -> r.rightText.contains("\"promo\"") && r.rightHighlight == JmxDiffBuilder.LineHighlight.ADDED));

        // 2. XML Order: ${orderId} stays NORMAL, <env> CHANGED, <extra> ADDED
        SamplerDiff xmlDiff = findByRecordedName(res, "XML Order");
        assertNotNull(xmlDiff);
        JmxDiffBuilder.PairDiff xmlUi = JmxDiffBuilder.buildDiff(xmlDiff.enhanced, xmlDiff.recorded, opts);
        assertTrue(xmlUi.rows.stream().anyMatch(r -> r.leftText.contains("${orderId}") && r.leftHighlight == JmxDiffBuilder.LineHighlight.NORMAL));
        assertTrue(xmlUi.rows.stream().anyMatch(r -> r.rightText.contains("<extra>") && r.rightHighlight == JmxDiffBuilder.LineHighlight.ADDED));

        // 3. GraphQL User: ${uid} in query + variables ignored cleanly -> MATCHED!
        SamplerDiff gqlDiff = findByRecordedName(res, "GraphQL User");
        assertNotNull(gqlDiff);
        assertEquals(Status.MATCHED, gqlDiff.status);
    }

    @Test
    void loadsJmxContainingInvalidXmlCharacterReferences(@TempDir File tmp) throws Exception {
        String dirtyXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Dirty\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG\" enabled=\"true\"/><hashTree>\n"
                + "  <HTTPSamplerProxy testname=\"BadRef&#x0;Sampler\" enabled=\"true\">\n"
                + "    <stringProp name=\"HTTPSampler.path\">/api/v1/test</stringProp>\n"
                + "    <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "    <boolProp name=\"HTTPSampler.postBodyRaw\">true</boolProp>\n"
                + "    <elementProp name=\"HTTPsampler.Arguments\" elementType=\"Arguments\"><collectionProp name=\"Arguments.arguments\">\n"
                + "      <elementProp name=\"\" elementType=\"HTTPArgument\"><stringProp name=\"Argument.value\">a&#x0;b&#0;c&#x1F;d\u0001e</stringProp></elementProp>\n"
                + "    </collectionProp></elementProp>\n"
                + "  </HTTPSamplerProxy><hashTree/>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        File f = new File(tmp, "invalid-xml-chars.jmx");
        Files.write(f.toPath(), dirtyXml.getBytes(StandardCharsets.UTF_8));

        JmxScript script = JmxScript.fromFile(f);
        assertEquals(1, script.samplers.size());
        assertEquals("BadRefSampler", script.samplers.get(0).name);
        assertEquals("abcde", script.samplers.get(0).bodyRaw);
    }

    @Test
    void matchesDynamicPlaceholdersAndFlagsMissingAsRemovedAndMethodDiffAsChanged(@TempDir File tmp) throws Exception {
        String baseXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Base\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"TX\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Traffic Literal\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/traffic/test/v1/${number}</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"Traffic Var\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/traffic/info/v1/${number}</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"Method Changed\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/orders</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"Removed Profile\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/users/profile?id=1</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        String cmpXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<jmeterTestPlan version=\"1.2\" properties=\"5.0\" jmeter=\"5.6.3\"><hashTree>\n"
                + "<TestPlan testname=\"Compare\" enabled=\"true\"/><hashTree>\n"
                + "<ThreadGroup testname=\"TG\" enabled=\"true\"/><hashTree>\n"
                + "  <TransactionController testname=\"TX\" enabled=\"true\"/><hashTree>\n"
                + "    <HTTPSamplerProxy testname=\"Traffic Literal\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/traffic/test/v1/2436363</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"Traffic Var\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/traffic/info/v1/${dummy}</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"Method Changed\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/orders</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">POST</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "    <HTTPSamplerProxy testname=\"New Profile\" enabled=\"true\">\n"
                + "      <stringProp name=\"HTTPSampler.path\">/api/v1/accounts/profile?id=1</stringProp>\n"
                + "      <stringProp name=\"HTTPSampler.method\">GET</stringProp>\n"
                + "    </HTTPSamplerProxy><hashTree/>\n"
                + "  </hashTree>\n"
                + "</hashTree></hashTree></hashTree></jmeterTestPlan>";

        File fb = new File(tmp, "m-base.jmx");
        File fc = new File(tmp, "m-cmp.jmx");
        Files.write(fb.toPath(), baseXml.getBytes(StandardCharsets.UTF_8));
        Files.write(fc.toPath(), cmpXml.getBytes(StandardCharsets.UTF_8));

        Options opts = new Options();
        opts.matchByNameWhenUnmatched = true; // simulate scoped TG/TX compare mode
        CompareResult res = JmxCompare.compare(JmxScript.fromFile(fb), JmxScript.fromFile(fc), opts);

        // /traffic/test/v1/${number} == /traffic/test/v1/2436363 -> MATCHED
        SamplerDiff lit = findByRecordedName(res, "Traffic Literal");
        assertNotNull(lit);
        assertEquals(Status.MATCHED, lit.status);

        // /traffic/info/v1/${number} == /traffic/info/v1/${dummy} -> MATCHED
        SamplerDiff varPair = findByRecordedName(res, "Traffic Var");
        assertNotNull(varPair);
        assertEquals(Status.MATCHED, varPair.status);

        // GET /api/v1/orders vs POST /api/v1/orders -> VALUE_CHANGED (Changed on both sides)
        SamplerDiff methodDiff = findByRecordedName(res, "Method Changed");
        assertNotNull(methodDiff);
        assertEquals(Status.VALUE_CHANGED, methodDiff.status);
        assertNotNull(methodDiff.enhanced);
        assertNotNull(methodDiff.recorded);

        // /api/v1/users/profile missing in compare must be REMOVED (NOT paired with /api/v1/accounts/profile)
        assertEquals(1, res.removedApis);
        assertEquals(1, res.addedApis);
    }
}
