package com.codearcheology.analysis.ast;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterCpp;
import org.treesitter.TreeSitterCSharp;
import org.treesitter.TreeSitterGo;
import org.treesitter.TreeSitterJava;
import org.treesitter.TreeSitterJavascript;
import org.treesitter.TreeSitterPhp;
import org.treesitter.TreeSitterPython;
import org.treesitter.TreeSitterRuby;
// import org.treesitter.TreeSitterRust; // ⚠️ DISABLED — crashes JVM on Windows
import org.treesitter.TreeSitterTypescript;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
public class UniversalAstParser {

    @Getter
    @AllArgsConstructor
    private static class LanguageConfig {
        private TSLanguage language;
        private List<String> functionNodeTypes;
        private String signatureDelimiter;
    }

    private final Map<String, LanguageConfig> languageRegistry = new HashMap<>();

    public UniversalAstParser() {
        languageRegistry.put("java", new LanguageConfig(
                new TreeSitterJava(), Arrays.asList("method_declaration"), "{"
        ));
        languageRegistry.put("py", new LanguageConfig(
                new TreeSitterPython(), Arrays.asList("function_definition"), ":"
        ));
        languageRegistry.put("js", new LanguageConfig(
                new TreeSitterJavascript(), Arrays.asList("function_declaration", "method_definition"), "{"
        ));
        LanguageConfig tsConfig = new LanguageConfig(
                new TreeSitterTypescript(), Arrays.asList("function_declaration", "method_definition"), "{"
        );
        languageRegistry.put("ts", tsConfig);
        languageRegistry.put("tsx", tsConfig);

        languageRegistry.put("go", new LanguageConfig(
                new TreeSitterGo(), Arrays.asList("function_declaration", "method_declaration"), "{"
        ));
        // ⚠️ DISABLED — TreeSitterRust grammar crashes JVM on Windows with
        // EXCEPTION_ACCESS_VIOLATION at x86_64-windows-tree-sitter.dll+0x61d2.
        // Crash is instant on any .rs file (before timeout fires) at the same native
        // offset every time — confirms a grammar DLL bug, not file content.
        // Re-enable when a fixed tree-sitter-rust Windows build is available.
        //
        // languageRegistry.put("rs", new LanguageConfig(
        //         new TreeSitterRust(), Arrays.asList("function_item"), "{"
        // ));
        LanguageConfig cppConfig = new LanguageConfig(
                new TreeSitterCpp(), Arrays.asList("function_definition"), "{"
        );
        languageRegistry.put("c", cppConfig);
        languageRegistry.put("cpp", cppConfig);
        languageRegistry.put("h", cppConfig);

        languageRegistry.put("cs", new LanguageConfig(
                new TreeSitterCSharp(), Arrays.asList("method_declaration"), "{"
        ));
        languageRegistry.put("rb", new LanguageConfig(
                new TreeSitterRuby(), Arrays.asList("method"), "\n"
        ));
        languageRegistry.put("php", new LanguageConfig(
                new TreeSitterPhp(), Arrays.asList("method_declaration"), "{"
        ));
    }

    public boolean supportsExtension(String extension) {
        return extension != null && languageRegistry.containsKey(extension.toLowerCase());
    }

    public List<ParsedFunction> parse(String content, String fileExtension) {
        List<ParsedFunction> functions = new ArrayList<>();
        if (content == null || content.isBlank() || fileExtension == null) return functions;

        LanguageConfig config = languageRegistry.get(fileExtension.toLowerCase());
        if (config == null) return functions;

        TSParser parser = new TSParser();

        try {
            parser.setLanguage(config.getLanguage());

            // 🔥 CRASH PREVENTION: Set a parse timeout. If tree-sitter exceeds this budget
            // on a pathological file (deeply nested, huge, or binary-looking content),
            // parseString() returns null instead of crashing the JVM via native code.
            // 500ms is generous for any legitimate source file.
            parser.setTimeoutMicros(500_000L); // 500ms

            TSTree tree = parser.parseString(null, content);

            // 🔥 FIX: parseString() can return null (e.g. encoding issues, binary content
            // detected as code, or tree-sitter internal limits). Calling getRootNode() on
            // a null TSTree invokes ts_tree_root_node(0) in native code → JVM crash.
            if (tree == null) {
                log.warn("tree-sitter returned null TSTree for {} file — skipping", fileExtension);
                return functions;
            }

            TSNode rootNode = tree.getRootNode();

            // Also guard against a valid TSTree that wraps a null root (edge case in
            // tree-sitter's C API when the input causes an internal parse failure).
            if (rootNode == null || rootNode.isNull()) {
                log.warn("tree-sitter returned null root node for {} file — skipping", fileExtension);
                return functions;
            }

            walkTreeAndExtractFunctions(rootNode, content, config, functions);

        } catch (Exception e) {
            log.warn("Failed to parse {} file natively. Error: {}", fileExtension, e.getMessage());
        } finally {
            // TSParser has no close() — it uses a Cleaner finalizer internally.
            // reset() releases the language reference and parser state eagerly.
            parser.reset();
        }

        return functions;
    }

    private void walkTreeAndExtractFunctions(TSNode node, String source, LanguageConfig config, List<ParsedFunction> functions) {
        if (node == null || node.isNull()) return;

        String type = node.getType();

        // 🚀 FAST PATH: Skip the deep internals of loops and statements.
        if (type.equals("block") || type.equals("suite") || type.equals("compound_statement")) {
            return;
        }

        if (config.getFunctionNodeTypes().contains(type)) {
            try {
                String name = extractFunctionName(node, source);
                String bodyText = getContent(source, node);
                String signature = extractSignature(bodyText, config.getSignatureDelimiter());

                functions.add(ParsedFunction.builder()
                        .name(name)
                        .signature(signature)
                        .startLine(node.getStartPoint().getRow() + 1)
                        .endLine(node.getEndPoint().getRow() + 1)
                        .bodyText(bodyText)
                        .cyclomaticComplexity(null)
                        .build());
            } catch (Exception e) {
                // Ignore malformed functions
            }

            // 🚀 FAST PATH: We found the function. Do not traverse its children.
            return;
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            walkTreeAndExtractFunctions(node.getChild(i), source, config, functions);
        }
    }

    private String extractFunctionName(TSNode functionNode, String source) {
        int count = functionNode.getChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = functionNode.getChild(i);
            String type = child.getType();
            if (type.equals("identifier") || type.equals("name") || type.equals("field_identifier")) {
                return getContent(source, child);
            }
        }
        return "anonymous_function";
    }

    private String getContent(String source, TSNode node) {
        int start = node.getStartByte();
        int end = node.getEndByte();
        if (start < 0 || end > source.length() || start > end) return "";
        return source.substring(start, end);
    }

    private String extractSignature(String bodyText, String delimiter) {
        int splitIndex = bodyText.indexOf(delimiter);
        if (splitIndex > 0) {
            return bodyText.substring(0, splitIndex).trim();
        }
        return bodyText.split("\n")[0].trim();
    }
}