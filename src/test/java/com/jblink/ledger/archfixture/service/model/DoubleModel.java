package com.jblink.ledger.archfixture.service.model;

/** Violates: a money record passed between layers holds a double. */
public record DoubleModel(double amount) {}
