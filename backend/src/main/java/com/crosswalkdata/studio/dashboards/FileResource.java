/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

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

  /** The dashboard's saved versions, newest first (CWBA-163). */
  @GET
  @Path( "/versions" )
  public Response versions( @QueryParam( "path" ) String path ) {
    return files().versions( path );
  }

  /** One saved version's text, for the read-only preview, the change list and restoring it (CWBA-163). */
  @GET
  @Path( "/version" )
  public Response version( @QueryParam( "path" ) String path, @QueryParam( "id" ) String id ) {
    return files().readVersion( path, id );
  }

  private static StudioFiles files() {
    return StudioFiles.of( "xboard", "xview", "xtable", "xdash", "xanalyzer" );
  }
}
