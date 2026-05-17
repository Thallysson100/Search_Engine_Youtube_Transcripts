package com.elasticsearch.search.domain;

public class IrrelevantSearchException extends Exception {
    public IrrelevantSearchException() {
        super("Search results are irrelevant");
     }
}
