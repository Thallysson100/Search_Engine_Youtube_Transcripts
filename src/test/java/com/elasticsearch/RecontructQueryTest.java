package com.elasticsearch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

public class RecontructQueryTest {

    private static final Logger log = LoggerFactory.getLogger(RecontructQueryTest.class.getName());


    @Test
    public void test() {

        String queryWithoutFilters = "2024 1 \"electron\"";
        String cleanSuggestion = "29.4 1 electron";

        log.info("Original query: {}", queryWithoutFilters);
        log.info("Clean suggestion: {}", cleanSuggestion);

        String quotesSplit = queryWithoutFilters.replaceAll("\"", " \" ");
        log.info("Quotes split: {}", quotesSplit);

        String[] originalQueryArray = queryWithoutFilters.replaceAll("\"", " \" ").split("\\s+");
        //remove empty strings from originalQueryArray
        originalQueryArray = Arrays.stream(originalQueryArray).filter(s -> !s.isBlank()).toArray(String[]::new);
        String[] cleanSggestionArray = cleanSuggestion.split("\\s+");

        log.info("Original query array: {}", Arrays.toString(originalQueryArray));
        log.info("Clean suggestion array: {}", Arrays.toString(cleanSggestionArray));

        StringBuilder resultBuilder = new StringBuilder();
        boolean inQuotes = false;
        int i = 0, j = 0;
        while (i < originalQueryArray.length) {
            if (originalQueryArray[i].equals("\"")) {
                if (inQuotes) {
                    resultBuilder.append("\" ");
                } else {
                    resultBuilder.append(" \"");
                }
                inQuotes = !inQuotes;
                i++;
            } else {
                resultBuilder.append(cleanSggestionArray[j]);
                if (i < originalQueryArray.length - 1 && !originalQueryArray[i + 1].equals("\"")) {
                    resultBuilder.append(" ");
                }
                i++;
                j++;          
            }
        }
    
        log.info("Resulting query: '{}'", resultBuilder.toString().trim());

        

    }
        
}
