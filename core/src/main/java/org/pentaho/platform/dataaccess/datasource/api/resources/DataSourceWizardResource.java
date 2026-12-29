/*!
 * This program is free software; you can redistribute it and/or modify it under the
 * terms of the GNU Lesser General Public License, version 2.1 as published by the Free Software
 * Foundation.
 *
 * You should have received a copy of the GNU Lesser General Public License along with this
 * program; if not, you can obtain a copy at http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html
 * or from the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * Copyright (c) 2002-2018 Hitachi Vantara.  All rights reserved.
 */

package org.pentaho.platform.dataaccess.datasource.api.resources;

import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import com.crosswalkdata.dataaccess.multipart.AclFormField;
import static jakarta.ws.rs.core.MediaType.APPLICATION_JSON;
import static jakarta.ws.rs.core.MediaType.APPLICATION_XML;
import static jakarta.ws.rs.core.MediaType.WILDCARD;
import static jakarta.ws.rs.core.Response.Status.CONFLICT;
import static jakarta.ws.rs.core.Response.Status.NOT_FOUND;
import static jakarta.ws.rs.core.Response.Status.UNAUTHORIZED;

import java.io.FileNotFoundException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.codehaus.enunciate.Facet;
import org.codehaus.enunciate.jaxrs.ResponseCode;
import org.codehaus.enunciate.jaxrs.StatusCodes;
import org.pentaho.platform.api.engine.PentahoAccessControlException;
import org.pentaho.platform.api.repository2.unified.webservices.RepositoryFileAclDto;
import com.crosswalkdata.dataaccess.datasource.api.resources.JsonRefusal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.pentaho.platform.api.repository2.unified.UnifiedRepositoryAccessDeniedException;
import org.pentaho.platform.dataaccess.datasource.api.DataSourceWizardService;
import org.pentaho.platform.plugin.services.importer.PlatformImportException;
import org.pentaho.platform.dataaccess.datasource.beans.LogicalModelSummary;
import org.pentaho.platform.dataaccess.datasource.wizard.service.DatasourceServiceException;
import org.pentaho.platform.dataaccess.datasource.wizard.service.messages.Messages;
import org.pentaho.platform.web.http.api.resources.JaxbList;

import org.glassfish.jersey.media.multipart.FormDataParam;

/**
 * This service allows for listing, download, and removal of DSW data sources in the BA Platform.
 */
@Path( "/data-access/api/datasource/dsw" )
public class DataSourceWizardResource {
  private static final String DATASOURCE_ACL = "acl";

  protected DataSourceWizardService service;
  protected ResourceUtil resourceUtil;

  public DataSourceWizardResource() {
    service = createDataSourceWizardService();
    resourceUtil = new ResourceUtil();
  }

  protected DataSourceWizardService createDataSourceWizardService() {
    return new DataSourceWizardService();
  }

  /**
   * Export the DSW data source for the given DSW ID.  The response will be zipped if there is
   * more than one file.  The response will contain an XMI and/or a mondrian cube definition file.
   *
   * <p><b>Example Request:</b><br />
   *    GET pentaho/plugin/data-access/api/datasource/dsw/domain/jmeter-dsw-pentaho-test.xmi
   * </p>
   *
   * @param dswId The id of the DSW datasource to export
   *
   * @return A Response object containing the encrypted DSW data source files.
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *          An encrypted .XMI file or a .zip with encoded .XMI files
   *    </pre>
   */
  @GET
  @Path( "/domain/{dswId : .+}" )
  @Produces( WILDCARD )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "DSW datasource export succeeded." ),
    @ResponseCode( code = 401, condition = "User is not authorized to export DSW datasource." ),
    @ResponseCode( code = 500, condition = "Failure to export DSW datasource." )
    } )
  public Response downloadDsw( @PathParam( "dswId" ) String dswId ) {
    try {
      Map<String, InputStream> fileData = service.doGetDSWFilesAsDownload( dswId );
      return createAttachment( fileData, dswId );
    } catch ( PentahoAccessControlException e ) {
      return buildUnauthorizedResponse();
    } catch ( UnifiedRepositoryAccessDeniedException e ) {
      // the message says which permission is missing
      return JsonRefusal.forbidden( e.getMessage() );
    }
  }

  /**
   * Remove the DSW data source for a given DSW ID.
   *
   * <p><b>Example Request:</b><br />
   *    DELETE pentaho/plugin/data-access/api/datasource/dsw/domain/jmeter-dsw-pentaho-test.xmi/remove
   *
   * @param dswId The id of the DSW datasource to remove
   *
   * @return A 200 response code representing the successful removal of the DSW datasource.
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *      This response does not contain data.
   *    </pre>
   */
  @DELETE
  @Path( "/domain/{dswId : .+}" )
  @Produces( WILDCARD )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "DSW datasource removed successfully." ),
    @ResponseCode( code = 401, condition = "User is not authorized to remove DSW datasource." )
    } )
  public Response remove( @PathParam( "dswId" ) String dswId ) {
    try {
      service.removeDSW( dswId );
      return buildOkResponse();
    } catch ( PentahoAccessControlException e ) {
      throw new WebApplicationException( Response.Status.UNAUTHORIZED );
    } catch ( UnifiedRepositoryAccessDeniedException e ) {
      return JsonRefusal.forbidden( e.getMessage() );
    }
  }

  /**
   * Get the DSW datasource IDs.
   *
   * <p><b>Example Request:</b><br />
   *    GET pentaho/plugin/data-access/api/datasource/dsw/domain
   * </p>
   *
   * @return JaxbList<String> of DSW datasource IDs
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *      {
   *        "Item": [
   *          {
   *            "@type": "xs:string",
   *            "$": "jmeter-dsw-pentaho-test.xmi"
   *          }
   *        ]
   *      }
   *    </pre>
   */
  @GET
  @Path( "/domain" )
  @Produces( { APPLICATION_XML, APPLICATION_JSON } )
  public JaxbList<String> getDSWDIds() {
    return createNewJaxbList( service.getDSWDatasourceIds() );
  }

  protected Response buildOkResponse() {
    return Response.ok().build();
  }

  protected Response buildOkResponse( String dswId ) {
    return Response.ok( dswId ).build();
  }

  protected Response buildServerErrorResponse() {
    return Response.serverError().build();
  }

  protected Response buildUnauthorizedResponse() {
    return Response.status( UNAUTHORIZED ).build();
  }

  protected Response buildBadRequestResponse( String message ) {
    return Response.status( Response.Status.BAD_REQUEST ).entity( message ).build();
  }

  protected Response buildConfilictResponse( String message ) {
    return Response.status( Response.Status.CONFLICT ).entity( message ).build();
  }

  protected Response createAttachment( Map<String, InputStream> fileData, String dswId ) {
    return resourceUtil.createAttachment( fileData, dswId );
  }

  protected JaxbList<String> createNewJaxbList( List<String> DSWDatasources ) {
    return new JaxbList<String>( DSWDatasources );
  }

  /**
   * Publish a DSW from a Metadata XMI file.
   *
   * <p><b>Example Request:</b><br />
   *    PUT pentaho/plugin/data-access/api/datasource/dsw/import
   * <br /><b>PUT data:</b>
   *  <pre function="syntax.xml">
   *
   *  </pre>
   * </p>
   *
   * @param domainId The domain to publish to. Must end in '.xmi'.
   * @param metadataFile InputStream with the DSW XMI file
   * @param overwrite Flag for overwriting existing version of the file
   * @param checkConnection Only publish if the required connection exists
   * @param acl acl information for the data source. This parameter is optional.
   *
   * @return A jax-rs Response object with the appropriate status code, header, and body.
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *
   *    </pre>
   * TODO:  Change path to /datasource/dsw/{dswId:.+} replace Error Responses with WebApplicationException
   **/
  @PUT
  @Path( "/import" )
  @Consumes( MediaType.MULTIPART_FORM_DATA )
  @Produces( MediaType.TEXT_PLAIN )
  @Facet( name = "Unsupported" )
  public Response publishDsw(
      @FormDataParam( "domainId" ) final String domainId,
      @FormDataParam( "metadataFile" ) InputStream metadataFile,
      @FormDataParam( "overwrite" ) @DefaultValue( "false" ) boolean overwrite,
      @FormDataParam( "checkConnection" ) @DefaultValue( "false" ) boolean checkConnection,
      @FormDataParam( DATASOURCE_ACL ) FormDataBodyPart acl ) {
    RepositoryFileAclDto aclDto = AclFormField.read( acl );
    try {
      final String dswId = service.publishDsw( domainId, metadataFile, overwrite, checkConnection, aclDto );
      return buildOkResponse( dswId );
    } catch ( PentahoAccessControlException e ) {
      return buildUnauthorizedResponse();
    } catch ( IllegalArgumentException e ) {
      return buildBadRequestResponse( e.getMessage() );
    } catch ( DataSourceWizardService.DswPublishValidationException e ) {
      return buildConfilictResponse( e.getMessage() );
    } catch ( PlatformImportException e ) {
      return importFailed( e );
    } catch ( Exception e ) {
      return buildServerErrorResponse();
    }
  }

  /**
   * Imports metadata(xmi) file and its related localization bundle files
   * from temporary directory
   * Should be called after the /datasource/metadata/uploadxmi
   * @param domainId
   * @param jsonFileList
   * @param overwrite
   * @param checkConnection
   * @param acl
   * @return
   */
  @POST
  @Path( "/import/uploaded" )
  @Consumes( MediaType.APPLICATION_FORM_URLENCODED )
  @Produces( MediaType.TEXT_PLAIN )
  @StatusCodes( {
      @ResponseCode( code = 200, condition = "File successfully imported." ),
      @ResponseCode( code = 401, condition = "User is not authorized" )
    } )
  public Response publishDswFromTemp( @FormParam( "domainId" ) String domainId,
                                        @FormParam ( "jsonFileList" ) String fileList,
                                        @FormParam( "overwrite" ) @DefaultValue( "false" ) boolean overwrite,
                                        @FormParam( "checkConnection" ) @DefaultValue( "false" ) boolean checkConnection,
                                        @FormParam( DATASOURCE_ACL ) RepositoryFileAclDto acl ) {
    try {
      String dswId = service.publishDswFromTemp( domainId, new MetadataTempFilesListDto( fileList ), overwrite, checkConnection, acl );

      return buildOkResponse( dswId );
    } catch ( PentahoAccessControlException e ) {
      return buildUnauthorizedResponse();
    } catch ( IllegalArgumentException e ) {
      return buildBadRequestResponse( e.getMessage() );
    } catch ( DataSourceWizardService.DswPublishValidationException e ) {
      switch ( e.getType() ) {
        case OVERWRITE_CONFLICT: {
          return buildConfilictResponse( e.getMessage() );
        }
        default: {
          return buildBadRequestResponse( e.getMessage() );
        }
      }
    } catch ( PlatformImportException e ) {
      return importFailed( e );
    } catch ( Exception e ) {
      return buildServerErrorResponse();
    }
  }

  /**
   * Returns a list of datasource IDs from datasource wizard
   *
   * @return JaxbList<String> list of datasource IDs
   */
  @GET
  @Path( "/ids" )
  @Produces( { APPLICATION_XML, APPLICATION_JSON } )
  @Facet( name = "Unsupported" )
  public JaxbList<String> getDSWDatasourceIds() {
    return getDSWDIds();
  }

  /**
   * Export the DSW data source for the given DSW ID.  The response will be zipped if there is
   * more than one file.  The response will contain an XMI and/or a mondrian cube definition file.
   *
   * <p><b>Example Request:</b><br />
   *    GET pentaho/plugin/data-access/api/datasource/dsw/jmeter-dsw-pentaho-test.xmi/download
   * </p>
   *
   * @param dswId The id of the DSW datasource to export
   *
   * @return A Response object containing the encrypted DSW data source files.
   *
   * <p><b>Example Response:</b></p>
   *    <pre function="syntax.xml">
   *          An encrypted .XMI file or a .zip with encoded .XMI files
   *    </pre>
   */
  @GET
  @Path( "/{dswId : .+}/download" )
  @Produces( WILDCARD )
  @StatusCodes( {
      @ResponseCode( code = 200, condition = "DSW datasource export succeeded." ),
      @ResponseCode( code = 401, condition = "User is not authorized to export DSW datasource." ),
      @ResponseCode( code = 500, condition = "Failure to export DSW datasource." )
    } )
  public Response doGetDSWFilesAsDownload( @PathParam( "dswId" ) String dswId ) {
    return downloadDsw( dswId );
  }

  /**
   * Remove the metadata for a given metadata ID
   *
   * @param metadataId
   *          String ID of the metadata to remove
   *
   * @return Response ok if successful
   */
  @POST
  @Path( "/{dswId : .+}/remove" )
  @Produces( WILDCARD )
  @StatusCodes( {
      @ResponseCode( code = 200, condition = "DSW datasource removed successfully." ),
      @ResponseCode( code = 401, condition = "User is not authorized to remove DSW datasource." ),
    } )
  @Facet( name = "Unsupported" )
  public Response doRemoveMetadata( @PathParam( "dswId" ) String metadataId ) {
    return remove( metadataId );
  }

  /**
   * Get ACL for the DSW by name
   *
   * @param   dswId DSW data source name
   * @return  ACL or null if the data source doesn't have it
   * @throws  PentahoAccessControlException if the user doesn't have access
   */
  @GET
  @Path( "/{dswId : .+}/acl" )
  @Produces ( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
      @ResponseCode( code = 200, condition = "Successfully got the ACL" ),
      @ResponseCode( code = 401, condition = "Unauthorized" ),
      @ResponseCode( code = 404, condition = "ACL doesn't exist" ),
      @ResponseCode( code = 409, condition = "DSW doesn't exist" ),
      @ResponseCode(
          code = 500,
          condition = "ACL failed to be retrieved. This could be caused by an invalid path, or the file does not exist."
      )
      } )
      public RepositoryFileAclDto doGetDSWAcl( @PathParam( "dswId" ) String dswId ) {
    try {
      final RepositoryFileAclDto acl = service.getDSWAcl( dswId );
      if ( acl == null ) {
        throw new WebApplicationException( NOT_FOUND );
      }
      return acl;
    } catch ( FileNotFoundException e ) {
      throw new WebApplicationException( CONFLICT );
    } catch ( PentahoAccessControlException e ) {
      throw new WebApplicationException( UNAUTHORIZED );
    }
  }

  /**
   * Set ACL for the DSW
   *
   * @param dswId DSW name
   * @param acl   ACL to set
   * @return      response
   * @throws      PentahoAccessControlException if the user doesn't have access
   */
  @PUT
  @Path( "/{dswId : .+}/acl" )
  @Produces ( { APPLICATION_XML, APPLICATION_JSON } )
  @StatusCodes( {
      @ResponseCode( code = 200, condition = "Successfully updated the ACL" ),
      @ResponseCode( code = 401, condition = "Unauthorized" ),
      @ResponseCode( code = 409, condition = "DSW doesn't exist" ),
      @ResponseCode( code = 500, condition = "Failed to save acls due to another error." )
      } )
  public Response doSetDSWAcl( @PathParam( "dswId" ) String dswId, RepositoryFileAclDto acl )
    throws PentahoAccessControlException {
    try {
      service.setDSWAcl( dswId, acl );
      return buildOkResponse();
    } catch ( PentahoAccessControlException e ) {
      return buildUnauthorizedResponse();
    } catch ( FileNotFoundException e ) {
      return Response.status( CONFLICT ).build();
    } catch ( Exception e ) {
      return buildServerErrorResponse();
    }
  }

  /**
   * The models the caller may see in a context, for the script that opens the Helix console from User Console,
   * Analyzer and Interactive Reporting.
   *
   * <p><b>Example Request:</b><br />
   *    GET pentaho/plugin/data-access/api/datasource/dsw/logicalModels?context=analyzer
   * </p>
   *
   * @param context where the list is for; a model with a "visible" property shows only for the contexts it lists.
   *                Missing counts as empty.
   * @return a JSON array of objects with the members domainId, modelId and modelName
   */
  @GET
  @Path( "/logicalModels" )
  @Produces( APPLICATION_JSON )
  @StatusCodes( {
    @ResponseCode( code = 200, condition = "The models the user may see." ),
    @ResponseCode( code = 403, condition = "The user may not view data sources." ),
    @ResponseCode( code = 500, condition = "The models could not be listed." )
    } )
  public Response getLogicalModels( @QueryParam( "context" ) String context ) {
    try {
      List<Map<String, String>> models = new ArrayList<>();
      for ( LogicalModelSummary summary : service.getLogicalModels( context == null ? "" : context ) ) {
        Map<String, String> model = new LinkedHashMap<>();
        model.put( "domainId", summary.getDomainId() );
        model.put( "modelId", summary.getModelId() );
        model.put( "modelName", summary.getModelName() );
        models.add( model );
      }
      // written here, so that the answer does not depend on which JSON provider the plugin's server has
      return Response.ok( new ObjectMapper().writeValueAsString( models ) ).type( APPLICATION_JSON ).build();
    } catch ( JsonProcessingException e ) {
      return Response.serverError().build();
    } catch ( DatasourceServiceException e ) {
      if ( isPermissionDenied( e ) ) {
        return Refusals.forbidden();
      }
      return Response.serverError().build();
    }
  }

  /**
   * Deletes one model of a domain. Needs a CSRF token, like the other requests that change data.
   *
   * <p><b>Example Request:</b><br />
   *    DELETE pentaho/plugin/data-access/api/datasource/dsw/logicalModels?domainId=sales.xmi&amp;modelName=Orders
   * </p>
   *
   * @param domainId the domain that holds the model
   * @param modelName the model's name
   * @return 204 when the model was deleted
   */
  @DELETE
  @Path( "/logicalModels" )
  @Produces( APPLICATION_JSON )
  @StatusCodes( {
    @ResponseCode( code = 204, condition = "The model was deleted." ),
    @ResponseCode( code = 400, condition = "domainId or modelName is missing." ),
    @ResponseCode( code = 403, condition = "The user may not delete the model." ),
    @ResponseCode( code = 500, condition = "The model could not be deleted." )
    } )
  public Response deleteLogicalModel( @QueryParam( "domainId" ) String domainId,
      @QueryParam( "modelName" ) String modelName ) {
    if ( domainId == null || domainId.isEmpty() || modelName == null || modelName.isEmpty() ) {
      return Response.status( Response.Status.BAD_REQUEST ).build();
    }
    try {
      if ( !service.deleteLogicalModel( domainId, modelName ) ) {
        return Refusals.forbidden();
      }
      return Response.noContent().build();
    } catch ( DatasourceServiceException e ) {
      UnifiedRepositoryAccessDeniedException denied = JsonRefusal.find( e, UnifiedRepositoryAccessDeniedException.class );
      if ( denied != null ) {
        return JsonRefusal.forbidden( denied.getMessage() );
      }
      if ( isPermissionDenied( e ) ) {
        return Refusals.forbidden();
      }
      return Response.serverError().build();
    }
  }

  /** An import the platform refused for lack of permission is a 403 with its message; any other failure stays a 500. */
  private Response importFailed( PlatformImportException e ) {
    if ( e.getErrorStatus() == PlatformImportException.PUBLISH_USERNAME_PASSWORD_FAIL ) {
      return Response.status( Response.Status.FORBIDDEN ).entity( e.getMessage() ).type( MediaType.TEXT_PLAIN ).build();
    }
    return buildServerErrorResponse();
  }

  /** The service's refusal of a caller that may not view or use data sources, as opposed to a failure. */
  private static boolean isPermissionDenied( DatasourceServiceException e ) {
    return Messages.getErrorString( "DatasourceServiceImpl.ERROR_0001_PERMISSION_DENIED" ).equals( e.getMessage() );
  }
}
