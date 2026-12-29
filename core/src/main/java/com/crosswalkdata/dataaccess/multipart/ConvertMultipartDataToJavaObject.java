/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.dataaccess.multipart;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import org.glassfish.jersey.media.multipart.BodyPartEntity;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;

/**
 * Turns the text of a multipart form field into an object, whatever media type the part declares.
 * The text is read as XML when it starts with "&lt;" and as JSON otherwise.
 */
public final class ConvertMultipartDataToJavaObject {

  private static final ObjectMapper MAPPER = JsonMapper.builder()
    .enable( DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY )
    .disable( DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES )
    .build();

  private ConvertMultipartDataToJavaObject() {
  }

  /**
   * Reads the part's text into an instance of {@code type}.
   *
   * @param part the form field; may be null
   * @param type the class to read into
   * @return the object, or null when the part is missing or its text is empty or white space
   * @throws IllegalArgumentException when the text is neither valid XML nor valid JSON for {@code type}
   */
  public static <T> T jsonMultipartDataToJava( FormDataBodyPart part, Class<T> type ) {
    if ( part == null ) {
      return null;
    }
    String text = textOf( part );
    if ( text == null || text.trim().isEmpty() ) {
      return null;
    }
    String trimmed = text.trim();
    return trimmed.startsWith( "<" ) ? fromXml( trimmed, type ) : fromJson( trimmed, type );
  }

  static String textOf( FormDataBodyPart part ) {
    Object entity = part.getEntity();
    if ( entity == null ) {
      return null;
    }
    if ( entity instanceof String ) {
      return (String) entity;
    }
    if ( entity instanceof byte[] ) {
      return new String( (byte[]) entity, StandardCharsets.UTF_8 );
    }
    if ( entity instanceof BodyPartEntity ) {
      try ( InputStream in = ( (BodyPartEntity) entity ).getInputStream() ) {
        return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
      } catch ( IOException e ) {
        throw new IllegalArgumentException( "The form field could not be read", e );
      }
    }
    if ( entity instanceof InputStream ) {
      try ( InputStream in = (InputStream) entity ) {
        return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
      } catch ( IOException e ) {
        throw new IllegalArgumentException( "The form field could not be read", e );
      }
    }
    return entity.toString();
  }

  private static <T> T fromJson( String text, Class<T> type ) {
    try {
      return MAPPER.readValue( text, type );
    } catch ( IOException e ) {
      throw new IllegalArgumentException( "The form field is not valid JSON for " + type.getSimpleName(), e );
    }
  }

  private static <T> T fromXml( String text, Class<T> type ) {
    XMLStreamReader reader = null;
    try {
      reader = safeInputFactory().createXMLStreamReader( new StringReader( text ) );
      Unmarshaller unmarshaller = JAXBContext.newInstance( type ).createUnmarshaller();
      return unmarshaller.unmarshal( reader, type ).getValue();
    } catch ( JAXBException | XMLStreamException | RuntimeException e ) {
      throw new IllegalArgumentException( "The form field is not valid XML for " + type.getSimpleName(), e );
    } finally {
      if ( reader != null ) {
        try {
          reader.close();
        } catch ( XMLStreamException e ) {
          // nothing left to release
        }
      }
    }
  }

  // no DTDs and no external entities
  private static XMLInputFactory safeInputFactory() {
    XMLInputFactory factory = XMLInputFactory.newFactory();
    factory.setProperty( XMLInputFactory.SUPPORT_DTD, false );
    factory.setProperty( XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false );
    factory.setProperty( XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false );
    return factory;
  }
}
