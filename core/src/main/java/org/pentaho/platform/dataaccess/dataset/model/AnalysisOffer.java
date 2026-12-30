/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.model;

import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;

/**
 * CWBA-1271: whether a published dataset is offered for analysis (an analysis cube is made for it), and if not, why, as
 * far as its definition tells. Tools that read cubes show the reason instead of guessing it. Only the kind of reason is
 * given, never a rule.
 */
public final class AnalysisOffer {
  /** The dataset has row rules: they apply to reports, and an analysis cube would show every row (no cube is made). */
  public static final String ROW_SECURITY = "ROW_SECURITY";
  /** The dataset's model has fields but no measures: there is nothing to analyse (no cube is made). */
  public static final String NO_MEASURES = "NO_MEASURES";

  public final boolean available;
  /** Why not, when not available; null when it is. */
  public final String reason;

  private AnalysisOffer( boolean available, String reason ) {
    this.available = available;
    this.reason = reason;
  }

  /**
   * What the definition says, or null when it can't say: a model left to the modeler (it picks measures when publishing)
   * or an analysis model made independent of the dataset (CWBA-348, kept as it is).
   */
  public static AnalysisOffer of( DatasetDefinition d ) {
    if ( d == null || PublishedIds.catalogDetached( d ) ) {
      return null;
    }
    if ( RowSecurity.secured( d ) ) {
      return new AnalysisOffer( false, ROW_SECURITY );
    }
    DatasetDefinition.Model m = d.getModel();
    if ( m == null || ( m.getDimensions().isEmpty() && m.getMeasures().isEmpty() ) ) {
      return null;
    }
    return m.getMeasures().isEmpty() ? new AnalysisOffer( false, NO_MEASURES ) : new AnalysisOffer( true, null );
  }
}
