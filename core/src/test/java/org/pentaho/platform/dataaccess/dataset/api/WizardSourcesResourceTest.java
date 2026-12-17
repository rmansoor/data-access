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

package org.pentaho.platform.dataaccess.dataset.api;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.Response;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.metadata.util.XmiParser;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.migration.WizardSources;
import org.pentaho.platform.dataaccess.dataset.service.DatasetPermissions;
import org.pentaho.platform.dataaccess.dataset.service.DatasetService;
import org.pentaho.platform.dataaccess.dataset.service.InMemoryDatasetSharing;
import org.pentaho.platform.dataaccess.dataset.service.InMemoryDatasetStore;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** CWBA-64: the wizard source endpoints. */
public class WizardSourcesResourceTest {

  private DatasetsResource resource;

  @Before
  public void setUp() throws Exception {
    WizardSources.InMemory wizard = new WizardSources.InMemory();
    for ( String name : new String[] { "Sample_SQL_Query", "Sample_DB_Table_Joins" } ) {
      String xmi = Files.readString( Path.of( "src/test/resources/" + name + ".xmi" ) );
      wizard.add( name + ".xmi", new XmiParser().parseXmi( new ByteArrayInputStream( xmi.getBytes( StandardCharsets.UTF_8 ) ) ), xmi );
    }
    DatasetPermissions admin = new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true;
      }

      @Override
      public boolean canAdminister() {
        return true;
      }
    };
    InMemoryDatasetStore store = new InMemoryDatasetStore();
    InMemoryDatasetSharing sharing = new InMemoryDatasetSharing( () -> "admin", List::of );
    resource = new DatasetsResource( () -> new DatasetService( store, admin, () -> "admin", sharing,
      SourceAdapters.none().withWizardSources( wizard ) ) );
  }

  private static JsonNode body( Response r ) throws Exception {
    return DatasetJson.mapper().readTree( (String) r.getEntity() );
  }

  @Test
  public void listPreviewUpgradeAndDownloadTheOriginal() throws Exception {
    JsonNode sources = body( resource.wizardSources() ).get( "sources" );
    assertEquals( 2, sources.size() );
    assertEquals( "READY", sources.get( 0 ).get( "status" ).asText() );

    JsonNode preview = body( resource.wizardSource( "Sample_SQL_Query.xmi" ) );
    assertEquals( "SQL", preview.get( "kind" ).asText() );
    assertEquals( "select * from products", preview.at( "/definition/source/sql" ).asText() );
    assertEquals( 0, preview.at( "/publish/differences" ).size() );
    JsonNode chain = body( resource.wizardSource( "Sample_DB_Table_Joins.xmi" ) );
    // a chain of joins (a snowflake) publishes since CWBA-73
    assertTrue( chain.at( "/publish/unpublishable" ).isMissingNode() );
    assertEquals( 0, chain.at( "/publish/differences" ).size() );
    assertEquals( 1, chain.get( "notes" ).size() );

    Response created = resource.upgradeWizardSource( "Sample_SQL_Query.xmi", null );
    assertEquals( 201, created.getStatus() );
    assertEquals( "data-access/api/v2/datasets/sample-sql-query", created.getLocation().toString() );
    assertEquals( "SQL", body( created ).at( "/legacy/upgradedFrom" ).asText() );
    assertEquals( 200, resource.upgradeWizardSource( "Sample_SQL_Query.xmi", null ).getStatus() );

    JsonNode listed = body( resource.list() ).get( "datasets" ).get( 0 );
    assertEquals( "SQL", listed.at( "/upgraded/from" ).asText() );
    assertEquals( "Sample_SQL_Query.xmi", listed.at( "/upgraded/domainId" ).asText() );
    for ( JsonNode w : body( resource.wizardSources() ).get( "sources" ) ) {
      assertEquals( w.get( "domainId" ).asText(), w.get( "domainId" ).asText().startsWith( "Sample_SQL" ) ? "UPGRADED" : "READY",
        w.get( "status" ).asText() );
    }

    Response zip = resource.wizardOriginal( "sample-sql-query" );
    assertEquals( 200, zip.getStatus() );
    assertTrue( ( (byte[]) zip.getEntity() ).length > 1000 );
    assertEquals( 404, resource.wizardSource( "Nope.xmi" ).getStatus() );
    assertEquals( 404, resource.upgradeWizardSource( "Nope.xmi", null ).getStatus() );
  }
}
