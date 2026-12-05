package com.ieltspath.learning.application.assessment.port;

@FunctionalInterface
public interface PlacementPicker {
    int choose(int bound);
}
