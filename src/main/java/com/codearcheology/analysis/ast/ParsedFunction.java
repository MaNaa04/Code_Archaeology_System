package com.codearcheology.analysis.ast;
import lombok.Builder;
import lombok.Data;

@Data @Builder
public class ParsedFunction {
    private String name;
    private String signature;
    private int startLine;
    private int endLine;
    private String bodyText;
    private Integer cyclomaticComplexity;
}