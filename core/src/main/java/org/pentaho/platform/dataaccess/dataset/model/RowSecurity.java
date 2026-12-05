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

package org.pentaho.platform.dataaccess.dataset.model;

import org.pentaho.metadata.model.LogicalColumn;
import org.pentaho.metadata.model.LogicalModel;
import org.pentaho.metadata.model.LogicalTable;
import org.pentaho.metadata.model.concept.security.RowLevelSecurity;
import org.pentaho.metadata.util.RowLevelSecurityHelper;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.ColumnType;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition.RowRule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Row-level security of a dataset (CWBA-75), as a Pentaho Metadata constraint on its reporting model: Interactive
 * Reports, Report Designer and every metadata query add it for the person running them. One global formula, in the
 * idiom the metadata layer itself converts rules to, so that rules by role, by user and by user attribute combine:
 * <pre>
 *   OR(AND(IN("Sales";ROLES()); IN([LT_ORDERS.LC_TERRITORY];"EMEA";"APAC")); [LT_ORDERS.LC_TERRITORY] = "SESSION("region")")
 * </pre>
 * The platform expands USER(), ROLES() and SESSION("…") for the session (an attribute the session lacks gives no
 * rows). Anyone no rule grants sees no rows.
 */
public final class RowSecurity {

  private RowSecurity() {
  }

  /** Whether the dataset has any row rule. */
  public static boolean secured( DatasetDefinition d ) {
    return d.getSecurity() != null && !d.getSecurity().getRules().isEmpty();
  }

  /** What is wrong with a rule's value for a column of this type, or null. */
  public static String valueProblem( String value, ColumnType type ) {
    if ( value == null ) {
      return "is empty";
    }
    try {
      switch ( type ) {
        case INTEGER:
          Long.parseLong( value.trim() );
          return null;
        case DECIMAL:
          new BigDecimal( value.trim() );
          return null;
        case BOOLEAN:
          return "true".equalsIgnoreCase( value.trim() ) || "false".equalsIgnoreCase( value.trim() ) ? null : "must be true or false";
        case DATE:
          LocalDate.parse( value.trim() );
          return null;
        case TIMESTAMP:
          return "a rule can't match a date and time; use a date or text column";
        default:
          return null;
      }
    } catch ( NumberFormatException e ) {
      return "\"" + value + "\" is not a " + ( type == ColumnType.INTEGER ? "whole number" : "number" );
    } catch ( DateTimeParseException e ) {
      return "\"" + value + "\" is not a date (yyyy-mm-dd)";
    }
  }

  /** A value as the formula writes it for the column's type. */
  static String literal( String value, ColumnType type ) {
    switch ( type == null ? ColumnType.STRING : type ) {
      case INTEGER:
      case DECIMAL:
        return new BigDecimal( value.trim() ).toPlainString();
      case BOOLEAN:
        return Boolean.parseBoolean( value.trim() ) ? "TRUE()" : "FALSE()";
      case DATE:
        return "DATEVALUE(" + text( value.trim() ) + ")";
      default:
        return text( value );
    }
  }

  private static String text( String value ) {
    return "\"" + value.replace( "\"", "\"\"" ) + "\"";
  }

  /**
   * The formula granting rows, or null when the dataset has no rules.
   *
   * @param ref how a column is written, such as [LT_ORDERS.LC_TERRITORY]
   */
  public static String formula( DatasetDefinition d, Function<String, String> ref ) {
    if ( !secured( d ) ) {
      return null;
    }
    Map<String, ColumnType> types = new HashMap<>();
    d.getColumns().forEach( c -> types.put( c.getName(), c.getType() ) );
    List<String> grants = new ArrayList<>();
    for ( RowRule r : d.getSecurity().getRules() ) {
      String rows;
      if ( r.isAllRows() ) {
        rows = "TRUE()";
      } else if ( r.getAttribute() != null && !r.getAttribute().trim().isEmpty() ) {
        // The platform puts the attribute's value in place of SESSION("…"), between the quotes for text.
        ColumnType type = types.get( r.getColumn() );
        String session = "SESSION(\"" + r.getAttribute().trim() + "\")";
        boolean number = type == ColumnType.INTEGER || type == ColumnType.DECIMAL;
        rows = ref.apply( r.getColumn() ) + " = " + ( number ? session : "\"" + session + "\"" );
      } else {
        List<String> values = new ArrayList<>();
        r.getValues().forEach( v -> values.add( literal( v, types.get( r.getColumn() ) ) ) );
        rows = values.size() == 1 ? ref.apply( r.getColumn() ) + " = " + values.get( 0 )
          : "IN(" + ref.apply( r.getColumn() ) + ";" + String.join( ";", values ) + ")";
      }
      String who = r.getRole() != null && !r.getRole().trim().isEmpty() ? "IN(" + text( r.getRole().trim() ) + ";ROLES())"
        : r.getUser() != null && !r.getUser().trim().isEmpty() ? "IN(" + text( r.getUser().trim() ) + ";USER())" : null;
      grants.add( who == null ? rows : "AND(" + who + ";" + rows + ")" );
    }
    return grants.size() == 1 ? grants.get( 0 ) : "OR(" + String.join( ";", grants ) + ")";
  }

  /** Puts the dataset's rules on its reporting model. */
  static void apply( LogicalModel reporting, DatasetDefinition d, PhysicalSource source, List<String> tableIds ) {
    if ( reporting == null || !secured( d ) ) {
      return;
    }
    String formula = formula( d, column -> {
      Map.Entry<PhysicalSource.Table, String> at = source.ruleColumn( column );
      String tableId = tableIds.get( source.getTables().indexOf( at.getKey() ) );
      for ( LogicalTable lt : reporting.getLogicalTables() ) {
        for ( LogicalColumn lc : lt.getLogicalColumns() ) {
          if ( ( tableId + "\u0000" + at.getValue() ).equals( DatasetModelGenerator.fieldKey( lc ) ) ) {
            return "[" + lt.getId() + "." + lc.getId() + "]";
          }
        }
      }
      throw new IllegalStateException( "no field for " + column );
    } );
    reporting.setRowLevelSecurity( new RowLevelSecurity( formula ) );
  }

  /** The user of a preview "as a role": spaces and brackets, which no Pentaho account name has. */
  static final String NOBODY = "[ preview as a role ]";

  private static final Pattern SESSION = Pattern.compile( "SESSION\\(\"(.*?)\"\\)" );

  /**
   * The constraint for someone, as the platform works it out for a session: USER(), ROLES() and SESSION("…") expanded;
   * an attribute they lack gives no rows. For previews, including "as a role".
   *
   * @return null when the model has no row security
   */
  public static String constraint( LogicalModel model, String user, List<String> roles, Function<String, Object> attributes ) {
    RowLevelSecurity rls = model.getRowLevelSecurity();
    if ( rls == null || rls.getType() == RowLevelSecurity.Type.NONE ) {
      return null;
    }
    // ROLES() becomes the list of roles: never empty, or IN("Sales";) can't be read.
    List<String> some = roles == null || roles.isEmpty() ? List.of( NOBODY ) : roles;
    // USER() becomes the user: never empty either (IN("suzy";"") can't be read); a name no account has stands for nobody.
    String who = user == null || user.isEmpty() ? NOBODY : user;
    String formula = new RowLevelSecurityHelper().getOpenFormulaSecurityConstraint( rls, who, some );
    Matcher m = SESSION.matcher( formula );
    StringBuffer out = new StringBuffer();
    while ( m.find() ) {
      Object value = attributes == null ? null : attributes.apply( m.group( 1 ) );
      if ( value == null ) {
        return "FALSE()";
      }
      // Outside quotes the value is a number (a rule on a number column): anything else would break the query, so no rows.
      boolean quoted = m.start() > 0 && formula.charAt( m.start() - 1 ) == '"';
      if ( !quoted ) {
        try {
          new java.math.BigDecimal( value.toString().trim() );
        } catch ( NumberFormatException e ) {
          return "FALSE()";
        }
      }
      m.appendReplacement( out, Matcher.quoteReplacement( value.toString().replace( "\"", "\"\"" ) ) );
    }
    m.appendTail( out );
    return out.toString();
  }
}
