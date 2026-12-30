/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;

/** CWBA-1271: whether a dataset is offered for analysis, and the kind of reason when not. */
public class AnalysisOfferTest {

  private static DatasetDefinition dataset( boolean measure, boolean dimension ) {
    DatasetDefinition d = new DatasetDefinition();
    DatasetDefinition.Model m = new DatasetDefinition.Model();
    if ( measure ) {
      m.setMeasures( List.of( new DatasetDefinition.Measure() ) );
    }
    if ( dimension ) {
      m.setDimensions( List.of( new DatasetDefinition.Dimension() ) );
    }
    d.setModel( m );
    return d;
  }

  @Test
  public void aModelWithMeasuresIsOffered() {
    AnalysisOffer o = AnalysisOffer.of( dataset( true, true ) );
    assertTrue( o.available );
    assertNull( o.reason );
  }

  @Test
  public void rowSecurityKeepsItOutWhateverItsMeasures() {
    DatasetDefinition d = dataset( true, true );
    DatasetDefinition.Security s = new DatasetDefinition.Security();
    s.getRules().add( new DatasetDefinition.RowRule() );
    d.setSecurity( s );
    AnalysisOffer o = AnalysisOffer.of( d );
    assertFalse( o.available );
    assertEquals( AnalysisOffer.ROW_SECURITY, o.reason );
  }

  @Test
  public void aModelWithoutMeasuresHasNothingToAnalyse() {
    AnalysisOffer o = AnalysisOffer.of( dataset( false, true ) );
    assertFalse( o.available );
    assertEquals( AnalysisOffer.NO_MEASURES, o.reason );
  }

  @Test
  public void saysNothingWhenTheModelerPicksTheMeasures() {
    assertNull( "an empty model is made when publishing", AnalysisOffer.of( dataset( false, false ) ) );
    DatasetDefinition none = new DatasetDefinition();
    assertNull( AnalysisOffer.of( none ) );
    assertNull( AnalysisOffer.of( null ) );
  }
}
