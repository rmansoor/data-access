/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.plugin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.pentaho.platform.plugin.services.pluginmgr.PluginClassLoader;

/**
 * The plugin may carry Apache POI 5.5.1 while the server (Kettle) has 4.1.1 on its own class path: the plugin class
 * loader, set to override as the plugin descriptor asks (loader="OVERRIDING"), loads POI from the plugin's lib first,
 * and the server's copy is not touched. The test loads both releases of the same classes side by side with the
 * platform's own {@link PluginClassLoader}; the jars are copied into target/poi by the build (core/pom.xml).
 */
public class PluginClassLoaderPoiTest {

  private static final String[] CLASSES = { "org.apache.poi.Version", "org.apache.poi.ss.usermodel.DateUtil",
    "org.apache.poi.openxml4j.opc.OPCPackage", "org.apache.poi.xssf.eventusermodel.XSSFReader" };

  private URLClassLoader server;
  private File pluginDir;

  @Before
  public void setUp() throws Exception {
    File serverDir = new File( System.getProperty( "poi.server.dir" ) );
    pluginDir = new File( System.getProperty( "poi.plugin.dir" ) );
    List<URL> urls = new ArrayList<>();
    for ( File jar : serverDir.listFiles( ( dir, name ) -> name.endsWith( ".jar" ) ) ) {
      urls.add( jar.toURI().toURL() );
    }
    assertEquals( "poi and poi-ooxml 4.1.1", 2, urls.size() );
    // the server side: nothing above it, so the only POI it can see is the one on its own path
    server = new URLClassLoader( urls.toArray( new URL[ 0 ] ), null );
  }

  private static String version( Class<?> poiVersion ) throws Exception {
    return (String) poiVersion.getMethod( "getVersion" ).invoke( null );
  }

  private static String jar( Class<?> type ) {
    return new File( type.getProtectionDomain().getCodeSource().getLocation().getPath() ).getName();
  }

  @Test
  public void theOverridingLoaderKeepsItsOwnPoiApartFromTheServers() throws Exception {
    PluginClassLoader plugin = new PluginClassLoader( pluginDir, server );
    plugin.setOverrideLoad( true );
    for ( String name : CLASSES ) {
      Class<?> mine = plugin.loadClass( name );
      Class<?> theirs = server.loadClass( name );
      assertSame( name + " comes from the plugin's lib", plugin, mine.getClassLoader() );
      assertSame( name + " on the server stays on the server", server, theirs.getClassLoader() );
      assertNotSame( name, mine, theirs );
      assertTrue( jar( mine ), jar( mine ).contains( "5.5.1" ) );
      assertTrue( jar( theirs ), jar( theirs ).contains( "4.1.1" ) );
    }
    assertEquals( "5.5.1", version( plugin.loadClass( "org.apache.poi.Version" ) ) );
    assertEquals( "4.1.1", version( server.loadClass( "org.apache.poi.Version" ) ) );
  }

  /** Why the descriptor says OVERRIDING: the default loader would hand out the server's release. */
  @Test
  public void aLoaderThatDelegatesFirstWouldGiveThePluginTheServersPoi() throws Exception {
    PluginClassLoader plugin = new PluginClassLoader( pluginDir, server );
    assertEquals( "4.1.1", version( plugin.loadClass( "org.apache.poi.Version" ) ) );
  }

  @Test
  public void theDescriptorAsksForTheOverridingLoader() throws Exception {
    String descriptor = new String( java.nio.file.Files.readAllBytes( new File(
      "../assemblies/data-access-plugin/src/main/resources/plugin.xml" ).toPath() ), java.nio.charset.StandardCharsets.UTF_8 );
    assertTrue( descriptor.contains( "loader=\"OVERRIDING\"" ) );
  }
}
