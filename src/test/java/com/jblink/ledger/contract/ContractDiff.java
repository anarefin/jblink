package com.jblink.ledger.contract;

import com.jblink.ledger.contract.ApiContract.Operation;
import com.jblink.ledger.contract.ApiContract.SchemaShape;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Diffs a generated contract against the 05 baseline (05 API-10, 10 §1). A problem is any missing
 * or extra operation, a changed success code, credential, tag or body type, and any renamed,
 * retyped, newly required or no-longer-required field of a schema an implemented endpoint uses.
 *
 * <p>Endpoints 05 lists that are not built yet are marked {@code pending} in the baseline. While
 * absent they are only reported. Once one lands its success codes, credential and tag are hard
 * checks at once; the schemas only it uses are noted until its ticket adds them to the baseline.
 */
final class ContractDiff {

  private static final Pattern REF = Pattern.compile("#(\\w+)");

  private ContractDiff() {}

  record Result(List<String> problems, List<String> pending, List<String> notes) {}

  static Result diff(ApiContract baseline, ApiContract generated) {
    List<String> problems = new ArrayList<>();
    List<String> pending = new ArrayList<>();
    List<String> notes = new ArrayList<>();
    Set<String> roots = new TreeSet<>();

    for (Map.Entry<String, Operation> entry : baseline.operations().entrySet()) {
      String key = entry.getKey();
      Operation expected = entry.getValue();
      Operation actual = generated.operations().get(key);
      if (actual == null) {
        if (expected.pending()) {
          pending.add(key + " (ticket " + expected.ticket() + ")");
        } else {
          problems.add(key + ": missing from the generated document");
        }
        continue;
      }
      compare(key, "success codes", expected.success(), actual.success(), problems);
      compare(key, "authenticated", expected.auth(), actual.auth(), problems);
      compare(key, "'extension' tag", expected.extension(), actual.extension(), problems);
      if (expected.pending()) {
        notes.add(key + " has landed: replace its pending entry with the generated one");
        continue;
      }
      compare(key, "request body", expected.request(), actual.request(), problems);
      compare(key, "response bodies", expected.responses(), actual.responses(), problems);
      refs(actual, roots);
    }
    for (Map.Entry<String, Operation> entry : generated.operations().entrySet()) {
      if (!baseline.operations().containsKey(entry.getKey())) {
        problems.add(entry.getKey() + ": not in the 05 baseline");
        refs(entry.getValue(), roots);
      }
    }

    Set<String> checked = closure(roots, generated);
    checked.addAll(baseline.schemas().keySet());
    for (String name : checked) {
      SchemaShape expected = baseline.schemas().get(name);
      SchemaShape actual = generated.schemas().get(name);
      if (expected == null) {
        problems.add("schema " + name + ": not in the 05 baseline");
      } else if (actual == null) {
        problems.add("schema " + name + ": missing from the generated document");
      } else {
        compareSchema(name, expected, actual, problems);
      }
    }
    for (String name : generated.schemas().keySet()) {
      if (!checked.contains(name)) {
        notes.add("schema " + name + " is unchecked (used only by pending endpoints)");
      }
    }
    return new Result(problems, pending, notes);
  }

  private static void compareSchema(
      String name, SchemaShape expected, SchemaShape actual, List<String> problems) {
    for (Map.Entry<String, String> p : expected.properties().entrySet()) {
      String field = name + "." + p.getKey();
      String type = actual.properties().get(p.getKey());
      if (type == null) {
        problems.add(field + ": missing (renamed or removed)");
      } else if (!type.equals(p.getValue())) {
        problems.add(field + ": retyped from " + p.getValue() + " to " + type);
      }
    }
    for (String p : actual.properties().keySet()) {
      if (!expected.properties().containsKey(p)) {
        problems.add(name + "." + p + ": not in the 05 baseline");
      }
    }
    for (String p : actual.required()) {
      if (expected.properties().containsKey(p) && !expected.required().contains(p)) {
        problems.add(name + "." + p + ": newly required");
      }
    }
    for (String p : expected.required()) {
      if (actual.properties().containsKey(p) && !actual.required().contains(p)) {
        problems.add(name + "." + p + ": no longer required (now optional)");
      }
    }
  }

  private static void compare(
      String key, String what, Object expected, Object actual, List<String> problems) {
    if (!Objects.equals(expected, actual)) {
      problems.add(key + ": " + what + " changed from " + expected + " to " + actual);
    }
  }

  private static void refs(Operation op, Set<String> into) {
    List<String> types = new ArrayList<>(op.responses().values());
    if (op.request() != null) {
      types.add(op.request());
    }
    types.forEach(t -> refs(t, into));
  }

  private static void refs(String type, Set<String> into) {
    Matcher m = REF.matcher(type);
    while (m.find()) {
      into.add(m.group(1));
    }
  }

  private static Set<String> closure(Set<String> roots, ApiContract generated) {
    Set<String> seen = new TreeSet<>();
    Deque<String> todo = new ArrayDeque<>(roots);
    while (!todo.isEmpty()) {
      String name = todo.pop();
      if (!seen.add(name)) {
        continue;
      }
      SchemaShape schema = generated.schemas().get(name);
      if (schema != null) {
        Set<String> next = new TreeSet<>();
        schema.properties().values().forEach(t -> refs(t, next));
        todo.addAll(next);
      }
    }
    return seen;
  }
}
