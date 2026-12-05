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
package org.pentaho.platform.dataaccess.dataset.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.Column;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.source.ColumnProfiler.ColumnProfile;
import org.pentaho.platform.dataaccess.dataset.source.JoinSuggestion;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The assistant's suggestions worked out on the server from the dataset's columns, their profiles and the database's
 * keys (CWBA-79): nothing is sent anywhere. Field types the values contradict; measures for numbers that aren't
 * identifiers; a time hierarchy from year, quarter, month columns; a geography from territory, country, state, city;
 * one-level dimensions for the remaining categories; joins between the tables.
 */
public final class RuleSuggester {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  /** Numbers that name things rather than count them: ORDERNUMBER, CUSTOMER_ID, PRODUCTCODE, POSTALCODE, PHONE. */
  private static final Pattern IDENTIFIER = Pattern.compile( "(?i).*(id|number|num|no|code|key|phone|zip|postal(code)?)$" );
  /** Numbers better averaged than summed: unit prices, rates, ratios; not totals (TOTALPRICE, SALES_AMOUNT add up). */
  private static final Pattern AVERAGED = Pattern.compile( "(?i)(?!.*(total|sum|amount|sales|revenue|extended|line)).*"
    + "(price|rate|percent|pct|ratio|avg|average|score|margin)(each)?$" );
  /** Columns that are a level of time, top first: the role and how its name reads. */
  private static final String[][] TIME = {
    { "Year", "(?i)(.*_)?(year|yr)(_id|_name)?" },
    { "Quarter", "(?i)(.*_)?(quarter|qtr)(_id|_name)?" },
    { "Month", "(?i)(.*_)?(month|mon)(_id|_name)?" },
    { "Week", "(?i)(.*_)?(week|wk)(_id|_name)?" },
    { "Day", "(?i)(.*_)?(day|date)(_id|_name)?" },
  };
  /** Columns that are a level of place, widest first. */
  private static final String[][] PLACE = {
    { "Territory", "(?i)(.*_)?(territory|region)" },
    { "Country", "(?i)(.*_)?(country|nation)(_name)?" },
    { "State", "(?i)(.*_)?(state|province|county)(_name)?" },
    { "City", "(?i)(.*_)?(city|town)(_name)?" },
  };
  /** A category with more values than this is a list, not something to slice by. */
  private static final long MAX_CATEGORY_VALUES = 1000;

  private RuleSuggester() {
  }

  /**
   * @param profiles each column's profile by its name, when known (types and how many distinct values)
   * @param joins    joins the database's keys suggest, the dataset's own left out
   */
  public static List<Suggestion> suggest( DatasetDefinition d, Map<String, ColumnProfile> profiles, List<JoinSuggestion> joins ) {
    List<Suggestion> out = new ArrayList<>();
    List<Column> kept = new ArrayList<>();
    for ( Column c : d.getColumns() ) {
      if ( c != null && !c.isHidden() && c.getName() != null ) {
        kept.add( c );
      }
    }
    types( out, kept, profiles );
    Map<String, ColumnType> typeOf = new LinkedHashMap<>();
    kept.forEach( c -> typeOf.put( c.getName(), suggestedType( c, profiles ) ) );

    DatasetDefinition.Model model = d.getModel();
    Set<String> measured = new HashSet<>();
    Set<String> measureNames = new HashSet<>();
    Set<String> levelled = new HashSet<>();
    Set<String> dimensionNames = new HashSet<>();
    if ( model != null ) {
      model.getMeasures().forEach( m -> {
        measureNames.add( lower( m.getName() ) );
        if ( m.getColumn() != null ) {
          measured.add( m.getColumn() );
        }
      } );
      model.getDimensions().forEach( dim -> {
        dimensionNames.add( lower( dim.getName() ) );
        levelled.addAll( dim.getLevels() );
      } );
    }

    String fact = fact( d );
    // Measures: numbers that count or amount to something, on the fact table.
    for ( Column c : kept ) {
      ColumnType t = typeOf.get( c.getName() );
      if ( ( t == ColumnType.INTEGER || t == ColumnType.DECIMAL ) && !identifier( c ) && !measured.contains( c.getName() )
        && !levelled.contains( c.getName() ) && !role( c, TIME ) && ( fact == null || fact.equals( c.getTable() ) || c.getTable() == null ) ) {
        String name = unique( label( c ), measureNames );
        boolean averaged = AVERAGED.matcher( c.getName() ).matches() || AVERAGED.matcher( sourceName( c ) ).matches();
        ObjectNode m = MAPPER.createObjectNode().put( "name", name ).put( "column", c.getName() ).put( "aggregation", averaged ? "AVERAGE" : "SUM" );
        if ( t == ColumnType.DECIMAL ) {
          m.put( "format", "#,##0.00" );
        }
        out.add( new Suggestion( Suggestion.Kind.MEASURE, Suggestion.Source.RULES, c.getName(), "Measure " + name + " ("
          + ( averaged ? "average" : "sum" ) + " of " + label( c ) + ")", averaged ? "A number that reads as a rate or price: averaged, "
          + "not summed" : "A number that isn't an identifier: totals add up", MAPPER.createObjectNode().set( "measure", m ) ) );
      }
    }

    // A time hierarchy and a geography, from how columns are named, on one table each.
    Set<String> used = new HashSet<>( levelled );
    hierarchy( out, kept, typeOf, TIME, "Time", true, used, dimensionNames, c -> true );
    hierarchy( out, kept, typeOf, PLACE, "Geography", false, used, dimensionNames, c -> typeOf.get( c.getName() ) == ColumnType.STRING );

    // One-level dimensions for the categories left: text, not too many values, not an identifier.
    for ( Column c : kept ) {
      if ( used.contains( c.getName() ) || typeOf.get( c.getName() ) != ColumnType.STRING ) {
        continue;
      }
      ColumnProfile p = profiles.get( c.getName() );
      if ( p != null && p.getDistinct() > MAX_CATEGORY_VALUES ) {
        continue;
      }
      if ( identifier( c ) ) {
        continue;
      }
      String name = unique( label( c ), dimensionNames );
      ObjectNode dim = MAPPER.createObjectNode().put( "name", name );
      dim.putArray( "levels" ).add( c.getName() );
      out.add( new Suggestion( Suggestion.Kind.HIERARCHY, Suggestion.Source.RULES, c.getName(), "Dimension " + name,
        p == null ? "A text column to break totals down by" : "A text column with " + p.getDistinct() + " values to break totals down by",
        MAPPER.createObjectNode().set( "dimension", dim ) ) );
      used.add( c.getName() );
    }

    // Joins the database's keys, or names, suggest.
    for ( JoinSuggestion j : joins ) {
      ObjectNode r = MAPPER.createObjectNode().put( "fromTable", j.getFromTable() ).put( "fromColumn", j.getFromColumn() )
        .put( "toTable", j.getToTable() ).put( "toColumn", j.getToColumn() ).put( "joinType", "INNER" ).put( "cardinality", "MANY_TO_ONE" );
      out.add( new Suggestion( Suggestion.Kind.JOIN, Suggestion.Source.RULES, j.getFromTable() + "." + j.getFromColumn() + ">" + j.getToTable(),
        "Join " + j.getFromTable() + " to " + j.getToTable() + " on " + j.getFromColumn(),
        "FOREIGN_KEY".equals( String.valueOf( j.getReason() ) ) ? "The database declares this key" : "Both tables have a " + j.getFromColumn() + " column",
        MAPPER.createObjectNode().set( "relationship", r ) ) );
    }
    return out;
  }

  /** Field types the values contradict: the profile read them as another type, nearly all of them. */
  private static void types( List<Suggestion> out, List<Column> kept, Map<String, ColumnProfile> profiles ) {
    for ( Column c : kept ) {
      ColumnProfile p = profiles.get( c.getName() );
      if ( c.isCalculated() || p == null || p.getType() == null || p.getType() == c.getType() || p.getTypeConfidence() == null
        || p.getTypeConfidence() < 0.98 || p.getValues() == 0 ) {
        continue;
      }
      out.add( new Suggestion( Suggestion.Kind.TYPE, Suggestion.Source.RULES, c.getName(), label( c ) + " as " + p.getType().name()
        .toLowerCase( Locale.ROOT ), Math.round( p.getTypeConfidence() * 100 ) + "% of its values read as " + p.getType().name()
        .toLowerCase( Locale.ROOT ), MAPPER.createObjectNode().put( "column", c.getName() ).put( "type", p.getType().name() ) ) );
    }
  }

  private static ColumnType suggestedType( Column c, Map<String, ColumnProfile> profiles ) {
    ColumnProfile p = profiles.get( c.getName() );
    if ( !c.isCalculated() && p != null && p.getType() != null && p.getTypeConfidence() != null && p.getTypeConfidence() >= 0.98
      && p.getValues() > 0 ) {
      return p.getType();
    }
    return c.getType();
  }

  /**
   * A hierarchy from columns named for its levels, all on one table, at least two levels, none used yet: the levels in
   * the order of {@code roles}, the first column found for each.
   */
  private static void hierarchy( List<Suggestion> out, List<Column> kept, Map<String, ColumnType> typeOf, String[][] roles, String name,
                                 boolean time, Set<String> used, Set<String> dimensionNames, Predicate<Column> fits ) {
    Map<String, List<Column>> byTable = new LinkedHashMap<>();
    for ( Column c : kept ) {
      if ( !used.contains( c.getName() ) && fits.test( c ) ) {
        byTable.computeIfAbsent( c.getTable() == null ? "" : c.getTable(), k -> new ArrayList<>() ).add( c );
      }
    }
    for ( List<Column> columns : byTable.values() ) {
      List<Column> levels = new ArrayList<>();
      List<String> roleNames = new ArrayList<>();
      for ( String[] role : roles ) {
        Pattern p = Pattern.compile( role[ 1 ] );
        // Prefer the column whose name is the role's own (MONTH_ID sorts; MONTH_NAME reads): the first one named so.
        for ( Column c : columns ) {
          if ( p.matcher( c.getName() ).matches() || p.matcher( sourceName( c ) ).matches() ) {
            levels.add( c );
            roleNames.add( role[ 0 ] );
            break;
          }
        }
      }
      if ( levels.size() < 2 ) {
        continue;
      }
      String dimName = unique( name, dimensionNames );
      ObjectNode dim = MAPPER.createObjectNode().put( "name", dimName );
      levels.forEach( c -> dim.withArray( "levels" ).add( c.getName() ) );
      if ( time ) {
        dim.put( "time", true );
      }
      out.add( new Suggestion( Suggestion.Kind.HIERARCHY, Suggestion.Source.RULES, dimName, ( time ? "Time dimension " : "Dimension " )
        + dimName + ": " + String.join( " › ", roleNames ), "Columns named for " + String.join( ", ", roleNames ).toLowerCase( Locale.ROOT )
        + ", one table", MAPPER.createObjectNode().set( "dimension", dim ) ) );
      levels.forEach( c -> used.add( c.getName() ) );
      return;
    }
  }

  private static boolean role( Column c, String[][] roles ) {
    for ( String[] r : roles ) {
      if ( c.getName().matches( r[ 1 ] ) || sourceName( c ).matches( r[ 1 ] ) ) {
        return true;
      }
    }
    return false;
  }

  /** The fact table of a dataset with joins: the one no join looks up. */
  private static String fact( DatasetDefinition d ) {
    if ( d.getRelationships().isEmpty() ) {
      return null;
    }
    Set<String> looked = new HashSet<>();
    d.getRelationships().forEach( r -> looked.add( r.getCardinality() == DatasetDefinition.Cardinality.ONE_TO_MANY ? r.getFromTable()
      : r.getToTable() ) );
    for ( String t : d.getSource() == null ? List.<String>of() : d.getSource().getTables() ) {
      if ( !looked.contains( t ) ) {
        return t;
      }
    }
    return null;
  }

  private static boolean identifier( Column c ) {
    return IDENTIFIER.matcher( c.getName() ).matches() || IDENTIFIER.matcher( sourceName( c ) ).matches();
  }

  private static String sourceName( Column c ) {
    return c.getSourceName() == null ? c.getName() : c.getSourceName();
  }

  static String label( Column c ) {
    if ( c.getLabel() != null && !c.getLabel().isBlank() ) {
      return c.getLabel().trim();
    }
    // QUANTITYORDERED -> Quantityordered; ORDER_DATE -> Order date
    String n = sourceName( c ).replace( '_', ' ' ).trim().toLowerCase( Locale.ROOT );
    return n.isEmpty() ? c.getName() : Character.toUpperCase( n.charAt( 0 ) ) + n.substring( 1 );
  }

  private static String unique( String name, Set<String> taken ) {
    String n = name;
    for ( int i = 2; taken.contains( lower( n ) ); i++ ) {
      n = name + " " + i;
    }
    taken.add( lower( n ) );
    return n;
  }

  private static String lower( String s ) {
    return s == null ? "" : s.toLowerCase( Locale.ROOT );
  }
}
