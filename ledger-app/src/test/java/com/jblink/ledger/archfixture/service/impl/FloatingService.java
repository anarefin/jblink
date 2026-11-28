package com.jblink.ledger.archfixture.service.impl;

/** Violates: a service computes money in floating point. */
public class FloatingService {
  public double fee(double amount) {
    return amount * 0.01;
  }
}
