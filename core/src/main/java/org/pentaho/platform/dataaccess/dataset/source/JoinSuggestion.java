/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

/**
 * A join a dataset's tables could use (CWBA-73), read from the many side: {@code fromTable.fromColumn} looks up
 * {@code toTable.toColumn}. {@code reason} says why it is suggested: the database declares the foreign key
 * ({@code FOREIGN_KEY}), or a column has the name of another table's one-column primary key ({@code NAME}).
 */
public final class JoinSuggestion {

  public enum Reason { FOREIGN_KEY, NAME }

  private final String fromTable;
  private final String fromColumn;
  private final String toTable;
  private final String toColumn;
  private final Reason reason;

  public JoinSuggestion( String fromTable, String fromColumn, String toTable, String toColumn, Reason reason ) {
    this.fromTable = fromTable;
    this.fromColumn = fromColumn;
    this.toTable = toTable;
    this.toColumn = toColumn;
    this.reason = reason;
  }

  public String getFromTable() {
    return fromTable;
  }

  public String getFromColumn() {
    return fromColumn;
  }

  public String getToTable() {
    return toTable;
  }

  public String getToColumn() {
    return toColumn;
  }

  public Reason getReason() {
    return reason;
  }
}
