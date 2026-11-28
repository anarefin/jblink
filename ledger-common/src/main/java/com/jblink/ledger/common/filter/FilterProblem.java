package com.jblink.ledger.common.filter;

/**
 * One reason a filter request was refused, reported in both {@code errors} and {@code
 * error_detail.details} (05 §13.1; Blnk {@code ParseError}).
 *
 * @param param the query parameter or filter field at fault
 */
public record FilterProblem(String param, String message) {}
