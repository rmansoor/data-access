/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.pentaho.database.model.IDatabaseConnection;
import org.pentaho.platform.api.data.IConnectorDialect;
import org.pentaho.platform.api.data.IConnectorSecrets;

/**
 * A test {@link IConnectorSecrets}: the behaviour tests need (sealed values tied to one connection's secrets id, saved
 * secrets kept for the same destination), with an encoding instead of encryption. No key, no platform-services.
 */
public class FakeConnectorSecrets implements IConnectorSecrets {

  /** What a sealed value starts with. */
  public static final String PREFIX = "test-sealed:";

  /** A sealed value of secret {@code name} of the connection whose secrets id is {@code id}. */
  public static String seal( String id, String name, String value ) {
    return PREFIX + id + ":" + name + ":" + Base64.getEncoder().encodeToString( value.getBytes( StandardCharsets.UTF_8 ) );
  }

  @Override
  public boolean isSealed( String value ) {
    return value != null && value.startsWith( PREFIX );
  }

  @Override
  public String stored( IDatabaseConnection connection, String name ) {
    if ( PASSWORD.equals( name ) ) {
      return connection.getPassword();
    }
    return connection.getAttributes() == null ? null : connection.getAttributes().get( name );
  }

  @Override
  public String reveal( IDatabaseConnection connection, String name ) {
    String value = stored( connection, name );
    if ( !isSealed( value ) ) {
      return value;
    }
    String[] parts = value.substring( PREFIX.length() ).split( ":", 3 );
    String id = connection.getAttributes() == null ? null : connection.getAttributes().get( SECRETS_ID );
    if ( parts.length != 3 || !parts[0].equals( id ) || !parts[1].equals( name ) ) {
      return null; // another connection's value does not open here
    }
    return new String( Base64.getDecoder().decode( parts[2] ), StandardCharsets.UTF_8 );
  }

  @Override
  public void beforeSave( IConnectorDialect dialect, IDatabaseConnection incoming, IDatabaseConnection saved ) {
    String savedId = saved == null || saved.getAttributes() == null ? null : saved.getAttributes().get( SECRETS_ID );
    String id = savedId != null ? savedId : UUID.randomUUID().toString();
    Map<String, String> attributes = new HashMap<>( incoming.getAttributes() == null ? Map.of() : incoming.getAttributes() );
    incoming.setAttributes( attributes );
    for ( String name : dialect.secretProperties() ) {
      String sent = stored( incoming, name );
      String kept = savedId == null ? null : stored( saved, name );
      String value;
      if ( isSealed( sent ) ) {
        if ( !sent.equals( kept ) ) {
          throw new Refused( "The saved " + name + " can't be kept; type it again" );
        }
        value = sent;
      } else if ( sent == null || sent.isEmpty() ) {
        if ( isSealed( kept ) && !sameDestination( dialect, incoming, saved ) ) {
          throw new Refused( "The saved " + name + " is only kept for the same settings; type it again" );
        }
        value = isSealed( kept ) ? kept : sent;
      } else {
        value = seal( id, name, sent );
      }
      if ( PASSWORD.equals( name ) ) {
        incoming.setPassword( value );
      } else if ( value != null ) {
        attributes.put( name, value );
      }
    }
    attributes.put( SECRETS_ID, id );
  }

  @Override
  public boolean sameDestination( IConnectorDialect dialect, IDatabaseConnection a, IDatabaseConnection b ) {
    return a != null && b != null && dialect.settings( a ).equals( dialect.settings( b ) );
  }
}
