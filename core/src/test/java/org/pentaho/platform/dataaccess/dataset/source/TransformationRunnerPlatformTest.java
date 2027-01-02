/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Map;

import org.junit.Test;

/**
 * CWBA-885: on a server without the Pipelines plugin, data-access can't see Kettle's engine. Its transformation
 * datasets then answer that they need the Pipelines plugin, and nothing of the engine is loaded, so data-access starts.
 */
public class TransformationRunnerPlatformTest {

  @Test
  public void withTheEngineTheServersRunnerIsKettles() {
    assertTrue( TransformationRunner.engineInstalled( getClass().getClassLoader() ) );
    assertTrue( TransformationRunner.platform() instanceof TransformationRunner.Kettle );
  }

  @Test
  public void aLoaderWithoutTheEngineDoesNotSeeIt() {
    // the platform class loader only: no Kettle, as data-access's loader without the Pipelines plugin
    ClassLoader noEngine = new URLClassLoader( new URL[ 0 ], ClassLoader.getPlatformClassLoader() );
    assertFalse( TransformationRunner.engineInstalled( noEngine ) );
  }

  @Test
  public void withoutTheEngineEveryCallSaysItNeedsThePipelinesPlugin() {
    TransformationRunner runner = new TransformationRunner.NoEngine();
    try {
      runner.describe( new byte[ 0 ] );
      fail( "describe without the engine" );
    } catch ( IOException e ) {
      assertEquals( "This needs the Pipelines plugin", e.getMessage() );
    }
    try {
      runner.run( new byte[ 0 ], "step", Map.of(), new ByteArrayOutputStream() );
      fail( "run without the engine" );
    } catch ( IOException e ) {
      assertEquals( "This needs the Pipelines plugin", e.getMessage() );
    }
  }
}
