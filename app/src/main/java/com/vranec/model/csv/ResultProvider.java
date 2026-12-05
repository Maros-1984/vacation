package com.vranec.model.csv;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BinaryOperator;
import java.util.stream.Collectors;

public interface ResultProvider {

    List<Result> getResults();

    default List<Result> getUniqueSortedResults() {
        return getResults().stream()
                .collect(Collectors.toMap(Result::getName, result -> result,
                        BinaryOperator.minBy(Comparator.comparingInt(Result::getPriceCzk)), LinkedHashMap::new))
                .values().stream()
                .sorted()
                .toList();
    }
}
