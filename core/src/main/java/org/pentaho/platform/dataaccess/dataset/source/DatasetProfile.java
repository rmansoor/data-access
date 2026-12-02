/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Hitachi Vantara, LLC : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2029-07-20
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset.source;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.List;

/** Each column's profile over the rows read: up to the limit asked for ({@code truncated} when the source has more). */
@JsonInclude( JsonInclude.Include.NON_NULL )
@JsonPropertyOrder( { "rows", "truncated", "typesFrom", "columns" } )
public final class DatasetProfile {

  /** Where the column types come from: FILE (detected from the text, so they have a confidence) or DATABASE. */
  public enum TypesFrom { FILE, DATABASE }

  private final long rows;
  private final boolean truncated;
  private final TypesFrom typesFrom;
  private final List<ColumnProfiler.ColumnProfile> columns;

  public DatasetProfile( long rows, boolean truncated, TypesFrom typesFrom, List<ColumnProfiler.ColumnProfile> columns ) {
    this.rows = rows;
    this.truncated = truncated;
    this.typesFrom = typesFrom;
    this.columns = columns;
  }

  public long getRows() {
    return rows;
  }

  public boolean isTruncated() {
    return truncated;
  }

  public TypesFrom getTypesFrom() {
    return typesFrom;
  }

  public List<ColumnProfiler.ColumnProfile> getColumns() {
    return columns;
  }
}
