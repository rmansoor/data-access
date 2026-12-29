/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.security.policy.rolebased.actions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The permission bundles answer the keys the actions ask for, in English and in German. */
public class DatasetCertifyActionTest {

  private static final String BASE = "org/pentaho/platform/dataaccess/security/policy/rolebased/actions/messages/messages";
  private static final String DESCRIPTION = DatasetCertifyAction.NAME + ".description";
  private Locale before;

  @Before
  public void rememberLocale() {
    before = Locale.getDefault();
  }

  @After
  public void restoreLocale() {
    Locale.setDefault( before );
  }

  private static Properties load( String suffix ) throws Exception {
    Properties p = new Properties();
    try ( InputStream in = DatasetCertifyActionTest.class.getClassLoader().getResourceAsStream( BASE + suffix + ".properties" ) ) {
      p.load( in );
    }
    return p;
  }

  @Test
  public void englishTexts() throws Exception {
    Properties en = load( "" );
    assertEquals( "Certify Datasets", en.getProperty( DatasetCertifyAction.NAME ) );
    assertTrue( en.getProperty( DESCRIPTION ).contains( "trusted" ) );
    assertEquals( "Manage Data Sources", en.getProperty( DatasourceManageAction.NAME ) );
  }

  @Test
  public void germanTextsDifferFromEnglishAndKeepTheUmlauts() throws Exception {
    Properties de = load( "_de" );
    assertEquals( "Datens\u00e4tze zertifizieren", de.getProperty( DatasetCertifyAction.NAME ) );
    assertTrue( de.getProperty( DESCRIPTION ).contains( "Begr\u00fcndung" ) );
    assertNotEquals( load( "" ).getProperty( DESCRIPTION ), de.getProperty( DESCRIPTION ) );
    assertEquals( "Datenquellen verwalten", de.getProperty( DatasourceManageAction.NAME ) );
  }

  @Test
  public void theActionAsksTheBundleForBothKeys() {
    Locale.setDefault( Locale.ENGLISH );
    DatasetCertifyAction action = new DatasetCertifyAction();
    assertEquals( DatasetCertifyAction.NAME, action.getName() );
    assertEquals( "Certify Datasets", action.getLocalizedDisplayName( "en" ) );
    assertFalse( action.getLocalizedDescription( "en" ).startsWith( "!" ) );
    assertTrue( action.getLocalizedDescription( "en" ).contains( "withdraw" ) );
  }

  /** Every key an action of this package asks for is in both bundles. */
  @Test
  public void everyKeyTheActionsAskForExists() throws Exception {
    Properties en = load( "" );
    Properties de = load( "_de" );
    for ( String key : new String[] { DatasourceManageAction.NAME, DatasetCertifyAction.NAME, DESCRIPTION } ) {
      assertTrue( key, en.containsKey( key ) );
      assertTrue( key, de.containsKey( key ) );
    }
    // the German file spells umlauts as escapes
    assertFalse( Pattern.compile( "[^\\x00-\\x7F]" ).matcher( new String(
      java.nio.file.Files.readAllBytes( java.nio.file.Paths.get( "src/main/resources/" + BASE + "_de.properties" ) ),
      java.nio.charset.StandardCharsets.ISO_8859_1 ) ).find() );
  }
}
