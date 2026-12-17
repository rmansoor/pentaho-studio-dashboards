package org.pentaho.studio.dashboards;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.pentaho.studio.common.StudioFiles;

/**
 * GET and PUT /pentaho/plugin/studio-dashboards/api/file?path=/public/x.xboard: dashboards, the files their widgets show, and the files the importer converts, opened and saved as the
 * signed-in user (CWBA-448). See {@link StudioFiles} for who gets what.
 */
@Path( "/studio-dashboards/api/file" )
public class FileResource {
  @GET
  public Response open( @QueryParam( "path" ) String path ) {
    return files().read( path );
  }

  @PUT
  @Consumes( MediaType.TEXT_PLAIN )
  public Response save( @QueryParam( "path" ) String path, byte[] content ) {
    return files().save( path, content );
  }

  private static StudioFiles files() {
    return StudioFiles.of( "xboard", "xview", "xtable", "xdash", "xanalyzer" );
  }
}
