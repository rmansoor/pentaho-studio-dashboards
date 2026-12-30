/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-820: only embed/ reads an embed token. Every JAX-RS resource the plugin has, now and later, is scanned: no
 * other resource takes the token header, and no other class names it, so a token never opens a general endpoint.
 */
class EmbedTokenHeaderTest {
  static final Set<String> TOKEN_ENDPOINTS = Set.of( "session", "refresh", "dashboard", "layout", "values", "widget" );

  @Test
  void onlyTheEmbedResourceReadsTheTokenHeader() throws Exception {
    java.nio.file.Path classes = java.nio.file.Paths.get( EmbedResource.class.getProtectionDomain().getCodeSource().getLocation().toURI() );
    List<String> resources = new ArrayList<>();
    Set<String> readers = new TreeSet<>();
    List<String> naming = new ArrayList<>();
    try ( Stream<java.nio.file.Path> files = Files.walk( classes ) ) {
      for ( java.nio.file.Path f : (Iterable<java.nio.file.Path>) files.filter( x -> x.toString().endsWith( ".class" ) )::iterator ) {
        String bytes = new String( Files.readAllBytes( f ), StandardCharsets.ISO_8859_1 );
        String name = classes.relativize( f ).toString().replace( java.io.File.separatorChar, '.' ).replaceAll( "\\.class$", "" );
        boolean embed = name.equals( EmbedResource.class.getName() ) || name.startsWith( EmbedResource.class.getName() + "$" );
        if ( !embed && ( bytes.contains( EmbedResource.TOKEN_HEADER ) || bytes.contains( EmbedResource.PARENT_HEADER ) ) ) {
          naming.add( name );
        }
        if ( !bytes.contains( "Ljakarta/ws/rs/" ) ) {
          continue; // no JAX-RS annotation at all
        }
        Class<?> c = Class.forName( name, false, EmbedResource.class.getClassLoader() );
        if ( !c.isAnnotationPresent( Path.class ) ) {
          continue;
        }
        resources.add( name );
        for ( Method m : c.getDeclaredMethods() ) {
          for ( Parameter p : m.getParameters() ) {
            HeaderParam h = p.getAnnotation( HeaderParam.class );
            if ( h != null && ( h.value().equalsIgnoreCase( EmbedResource.TOKEN_HEADER ) || h.value().equalsIgnoreCase( EmbedResource.PARENT_HEADER ) ) ) {
              readers.add( c.getSimpleName() + "." + m.getName() );
            }
          }
        }
      }
    }
    assertTrue( resources.size() > 10, "the scan found the plugin's resources: " + resources );
    assertTrue( resources.contains( EmbedResource.class.getName() ) );
    assertTrue( naming.isEmpty(), "only the embed resource names the token headers: " + naming );
    Set<String> expected = new TreeSet<>();
    TOKEN_ENDPOINTS.forEach( n -> expected.add( "EmbedResource." + n ) );
    assertEquals( expected, readers, "the token is read by these embed/ endpoints and nothing else" );
  }
}
