package ru.igranative.client;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NamedNodeMap;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Arrays;
import java.util.Collections;

/** Strict parser for the provider’s supported XML response fields. */
final class ProviderXml {
    private static Set<String> fields(String... names) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(names)));
    }
    private static Set<String> schema(String type) throws IOException {
        switch (type) {
            case "login": return fields("error", "authkey", "firstname", "contract_number");
            case "register": return fields("error", "abonement");
            case "push_status": return fields("error", "fcm_token");
            case "status": return fields("status", "dph_enable", "city", "speedtest_link", "webdav_api", "webdav_server");
            case "notify_token": return fields("error");
            case "settingssave": return fields("error");
            case "counters": return fields("error", "message_counter", "notification_counter");
            case "programs": return fields("error");
            case "servicecost": return fields("error");
            case "serviceorder": return fields("error");
            case "customer": return fields("error", "username", "balance", "current_debt_amount", "monthly_payment", "recommended_amount");
            default: throw new IOException("Неизвестный тип запроса");
        }
    }

    static Map<String, String> parse(String xml, String type) throws IOException {
        Set<String> allowed = schema(type);
        String required = "status".equals(type) ? "status" : "error";
        Element root = readRoot(xml);
        String rootName = name(root);
        if (isPage(root)) throw new IOException("Сервер вернул HTML вместо ответа API");

        // TikXml reads child names, while the tag its adapter writes may be different
        // from the server tag. Try the root itself and at most one envelope level.
        ArrayList<Map<String, String>> candidates = new ArrayList<>();
        addCandidate(candidates, root, allowed, required);
        for (Node node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element && !isPage((Element) node))
                addCandidate(candidates, (Element) node, allowed, required);
        }
        if (candidates.size() > 1) throw new IOException("Неоднозначная структура XML-ответа");
        if (candidates.size() == 1) return candidates.get(0);
        String safeRoot = rootName.matches("[A-Za-z_][A-Za-z0-9_.-]{0,39}") ? rootName : "неизвестный";
        throw new IOException("Неожиданный XML-ответ (тег: " + safeRoot + ", нет поля " + required + ")");
    }

    private static Element readRoot(String xml) throws IOException {
        if (xml == null || xml.length() > 262144) throw new IOException("Слишком большой ответ");
        String upper = xml.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY"))
            throw new IOException("Небезопасный ответ сервера");
        Element root;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setExpandEntityReferences(false);
            javax.xml.parsers.DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> { throw new SAXException("External entity blocked"); });
            root = builder.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (Exception e) {
            throw new IOException("Неверный формат ответа сервера: ожидался XML");
        }
        return root;
    }

    /** Customer endpoint uses <rss><tariffs><item>... and <payments><item>... . */
    static List<Map<String, String>> customerRows(String xml, String group) throws IOException {
        Set<String> allowed;
        if ("tariffs".equals(group)) allowed = fields("id", "name", "period", "dton", "dtoff", "price", "is_active", "is_editable");
        else if ("payments".equals(group)) allowed = fields("datetime", "amount", "comment");
        else if ("programs".equals(group)) allowed = fields("program_id", "p_name", "start_date", "stop_date", "live_url");
        else throw new IOException("Неизвестный список");
        Element root = readRoot(xml);
        if (!"rss".equals(name(root))) throw new IOException("Неожиданная структура личного кабинета");
        List<Map<String, String>> result = new ArrayList<>();
        boolean found = false;
        for (Node list = root.getFirstChild(); list != null; list = list.getNextSibling()) {
            if (!(list instanceof Element) || !group.equals(name(list))) continue;
            if (found) throw new IOException("Повторяющийся список");
            found = true;
            for (Node entry = list.getFirstChild(); entry != null; entry = entry.getNextSibling()) {
                if (!(entry instanceof Element) || !"item".equals(name(entry))) continue;
                Map<String, String> row = new LinkedHashMap<>();
                for (Node field = entry.getFirstChild(); field != null; field = field.getNextSibling()) {
                    if (field instanceof Element && allowed.contains(name(field))) {
                        boolean nested = false;
                        for (Node child = field.getFirstChild(); child != null; child = child.getNextSibling())
                            if (child instanceof Element) { nested = true; break; }
                        if (!nested) put(row, name(field), field.getTextContent());
                    }
                }
                result.add(row);
            }
        }
        return result;
    }

    /** Read-only price quote: rss/data/service_name + numeric error. */
    static Map<String, String> serviceCosts(String xml) throws IOException {
        if (!"0".equals(parse(xml, "servicecost").get("error")))
            throw new IOException("Сервер не предоставил стоимость услуг");
        Element root = readRoot(xml);
        if (!"rss".equals(name(root))) throw new IOException("Неизвестная структура стоимости");
        Map<String, String> result = new LinkedHashMap<>();
        boolean found = false;
        for (Node data = root.getFirstChild(); data != null; data = data.getNextSibling()) {
            if (!(data instanceof Element) || !"data".equals(name(data))) continue;
            if (found) throw new IOException("Повторяющийся список стоимости");
            found = true;
            for (Node n = data.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (!(n instanceof Element) || !name(n).matches("[a-z][a-z0-9_]{0,80}")) continue;
                boolean scalar = true;
                for (Node child = n.getFirstChild(); child != null; child = child.getNextSibling())
                    if (child instanceof Element) { scalar = false; break; }
                if (scalar) put(result, name(n), n.getTextContent());
            }
        }
        if (!found) throw new IOException("Нет списка стоимости услуг");
        return result;
    }

    private static void addCandidate(ArrayList<Map<String, String>> candidates, Element element,
                                     Set<String> allowed, String required) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        NamedNodeMap attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node n = attrs.item(i);
            String key = name(n);
            if (allowed.contains(key) && !"http://www.w3.org/2000/xmlns/".equals(n.getNamespaceURI()))
                put(result, key, n.getNodeValue());
        }
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element)) continue;
            String key = name(n);
            if (!allowed.contains(key)) continue;
            boolean nested = false;
            for (Node child = n.getFirstChild(); child != null; child = child.getNextSibling())
                if (child instanceof Element) { nested = true; break; }
            // A wrapper named "status" is possible; only scalar fields count.
            if (nested) continue;
            put(result, key, n.getTextContent());
        }
        if (result.containsKey(required)) {
            String code = result.get(required);
            if (code == null || !code.matches("-?[0-9]{1,9}"))
                throw new IOException("Некорректный код ответа API");
            candidates.add(result);
        }
    }
    private static void put(Map<String, String> result, String key, String value) throws IOException {
        if (result.containsKey(key)) throw new IOException("Повторяющееся поле ответа API");
        result.put(key, value == null ? "" : value.trim());
    }
    private static String name(Node n) {
        return n.getLocalName() == null ? n.getNodeName() : n.getLocalName();
    }
    private static boolean isPage(Element e) {
        String tag = name(e).toLowerCase(Locale.ROOT);
        return "html".equals(tag) || "body".equals(tag) || "head".equals(tag)
                || "script".equals(tag) || "form".equals(tag);
    }
}
