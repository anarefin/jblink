package com.jblink.ledger.archfixture.web.controller;

import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Violates the one-advice rule: error translation outside {@code web.advice}. */
@RestControllerAdvice
public class StrayErrorAdvice {}
