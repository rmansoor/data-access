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

package org.pentaho.platform.dataaccess.dataset.expression;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * A dataset calculation (CWBA-74): a calculated column, worked out on each row, or a calculated measure, worked out
 * from other measures' totals. One small language, written once and translated for each tool that runs it: Pentaho
 * Metadata formulas (Interactive Reports, Report Designer), SQL (Mondrian's expressions over columns) and MDX
 * (Mondrian's calculated measures).
 * <pre>
 *   [Profit] / [Sales]
 *   IF([Status] = 'Shipped', [Quantity] * [Price], 0)
 *   COALESCE([Discount], 0) + 1
 * </pre>
 * Names in square brackets; numbers; text in single quotes ('it''s'); TRUE, FALSE and NULL; + - * /; = &lt;&gt; &lt;
 * &lt;= &gt; &gt;=; AND, OR, NOT; IF(condition, then, else) and COALESCE(a, b, ...). A division by zero gives NULL
 * (empty) everywhere, rather than an error in one tool and infinity in another.
 */
public final class Expression {

  /** What is wrong, and where: {@code position} counts characters from 0. */
  public static final class Problem extends RuntimeException {
    private final int position;

    Problem( int position, String message ) {
      super( message );
      this.position = position;
    }

    public int getPosition() {
      return position;
    }

    /** "at 7: …", counting from 1 as people do. */
    public String describe() {
      return "at " + ( position + 1 ) + ": " + getMessage();
    }
  }

  // ------------------------------------------------------------------------------------------------
  // The tree

  /** A node of the expression, with where it starts. */
  public abstract static class Node {
    final int at;

    Node( int at ) {
      this.at = at;
    }
  }

  static final class Ref extends Node {
    final String name;

    Ref( int at, String name ) {
      super( at );
      this.name = name;
    }
  }

  static final class Num extends Node {
    final BigDecimal value;

    Num( int at, BigDecimal value ) {
      super( at );
      this.value = value;
    }
  }

  static final class Text extends Node {
    final String value;

    Text( int at, String value ) {
      super( at );
      this.value = value;
    }
  }

  /** TRUE, FALSE or NULL. */
  static final class Constant extends Node {
    final String word;

    Constant( int at, String word ) {
      super( at );
      this.word = word;
    }
  }

  static final class Unary extends Node {
    final String op;
    final Node operand;

    Unary( int at, String op, Node operand ) {
      super( at );
      this.op = op;
      this.operand = operand;
    }
  }

  static final class Binary extends Node {
    final String op;
    final Node left;
    final Node right;

    Binary( int at, String op, Node left, Node right ) {
      super( at );
      this.op = op;
      this.left = left;
      this.right = right;
    }
  }

  static final class Call extends Node {
    final String function;
    final List<Node> args;

    Call( int at, String function, List<Node> args ) {
      super( at );
      this.function = function;
      this.args = args;
    }
  }

  private final String text;
  private final Node root;

  private Expression( String text, Node root ) {
    this.text = text;
    this.root = root;
  }

  public String getText() {
    return text;
  }

  /**
   * Reads an expression.
   *
   * @throws Problem with the position of what can't be read
   */
  public static Expression parse( String text ) {
    if ( text == null || text.trim().isEmpty() ) {
      throw new Problem( 0, "is empty" );
    }
    Parser p = new Parser( text );
    Node root = p.or();
    p.skipSpace();
    if ( p.pos < text.length() ) {
      throw new Problem( p.pos, "unexpected \"" + text.charAt( p.pos ) + "\"" );
    }
    return new Expression( text, root );
  }

  /** The names it refers to, in order, each once. */
  public List<String> references() {
    Set<String> out = new LinkedHashSet<>();
    walk( root, n -> {
      if ( n instanceof Ref ) {
        out.add( ( (Ref) n ).name );
      }
    } );
    return new ArrayList<>( out );
  }

  /**
   * Checks every name it refers to.
   *
   * @param known   whether a name may be used
   * @param missing what to say about one that may not, such as "is not a column of this dataset"
   * @throws Problem at the first name that may not be used
   */
  public void checkReferences( java.util.function.Predicate<String> known, Function<String, String> missing ) {
    walk( root, n -> {
      if ( n instanceof Ref && !known.test( ( (Ref) n ).name ) ) {
        throw new Problem( n.at, "[" + ( (Ref) n ).name + "] " + missing.apply( ( (Ref) n ).name ) );
      }
    } );
  }

  private static void walk( Node n, java.util.function.Consumer<Node> visit ) {
    visit.accept( n );
    if ( n instanceof Unary ) {
      walk( ( (Unary) n ).operand, visit );
    } else if ( n instanceof Binary ) {
      walk( ( (Binary) n ).left, visit );
      walk( ( (Binary) n ).right, visit );
    } else if ( n instanceof Call ) {
      ( (Call) n ).args.forEach( a -> walk( a, visit ) );
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Translations

  /**
   * As a Pentaho Metadata (OpenFormula) formula: functions with ';' between arguments, IF as CASE.
   *
   * @param ref how a name is written, such as "[QUANTITYORDERED]" or "[LT_ORDERS.LC_SALES]"
   */
  public String toOpenFormula( Function<String, String> ref ) {
    return new Writer( Writer.Target.FORMULA, ref ).write( root );
  }

  /**
   * As SQL, for Mondrian's expressions over columns.
   *
   * @param ref how a name is written, such as "ORDERFACT"."QUANTITYORDERED", quoted for the database
   */
  public String toSql( Function<String, String> ref ) {
    return new Writer( Writer.Target.SQL, ref ).write( root );
  }

  /**
   * As MDX, for a Mondrian calculated measure.
   *
   * @param ref how a name is written, such as [Measures].[Sales]
   */
  public String toMdx( Function<String, String> ref ) {
    return new Writer( Writer.Target.MDX, ref ).write( root );
  }

  /** What a dividend is multiplied by in SQL, so that the quotient keeps decimals (see division). */
  static final String WIDEN = "1.0000000000";

  private static final class Writer {
    enum Target { FORMULA, SQL, MDX }

    final Target target;
    final Function<String, String> ref;

    Writer( Target target, Function<String, String> ref ) {
      this.target = target;
      this.ref = ref;
    }

    String write( Node n ) {
      if ( n instanceof Ref ) {
        return ref.apply( ( (Ref) n ).name );
      } else if ( n instanceof Num ) {
        return ( (Num) n ).value.toPlainString();
      } else if ( n instanceof Text ) {
        String v = ( (Text) n ).value;
        return target == Target.SQL ? "'" + v.replace( "'", "''" ) + "'" : "\"" + v.replace( "\"", "\"\"" ) + "\"";
      } else if ( n instanceof Constant ) {
        String w = ( (Constant) n ).word;
        switch ( target ) {
          case FORMULA:
            return w + "()";
          case MDX:
            return "NULL".equals( w ) ? "NULL" : w.equals( "TRUE" ) ? "True" : "False";
          default:
            // SQL has no boolean literal everywhere: 1 = 1 and 1 = 0 read the same in every database.
            return "NULL".equals( w ) ? "NULL" : w.equals( "TRUE" ) ? "(1 = 1)" : "(1 = 0)";
        }
      } else if ( n instanceof Unary ) {
        Unary u = (Unary) n;
        String operand = write( u.operand );
        if ( "-".equals( u.op ) ) {
          return "(-" + operand + ")";
        }
        return target == Target.FORMULA ? "NOT(" + operand + ")" : "(NOT " + operand + ")";
      } else if ( n instanceof Binary ) {
        return binary( (Binary) n );
      } else {
        return call( (Call) n );
      }
    }

    String binary( Binary b ) {
      String l = write( b.left );
      String r = write( b.right );
      switch ( b.op ) {
        case "AND":
        case "OR":
          return target == Target.FORMULA ? b.op + "(" + l + "; " + r + ")" : "(" + l + " " + b.op + " " + r + ")";
        case "/":
          // Nothing divided by zero: NULL, the same in every tool. In SQL the dividend is widened first: databases
          // divide whole numbers as whole numbers (7 / 2 = 3) and keep a decimal's scale (150.50 / 6 = 25.08); MDX
          // divides as doubles.
          switch ( target ) {
            case FORMULA:
              return "CASE(" + r + " = 0; NULL(); (" + l + " * " + WIDEN + ") / " + r + ")";
            case MDX:
              return "IIf(" + r + " = 0, NULL, " + l + " / " + r + ")";
            default:
              return "(CASE WHEN " + r + " = 0 THEN NULL ELSE (" + l + " * " + WIDEN + ") / " + r + " END)";
          }
        default:
          return "(" + l + " " + b.op + " " + r + ")";
      }
    }

    String call( Call c ) {
      List<String> args = new ArrayList<>();
      c.args.forEach( a -> args.add( write( a ) ) );
      if ( "IF".equals( c.function ) ) {
        switch ( target ) {
          case FORMULA:
            return "CASE(" + String.join( "; ", args ) + ")";
          case MDX:
            return "IIf(" + String.join( ", ", args ) + ")";
          default:
            return "(CASE WHEN " + args.get( 0 ) + " THEN " + args.get( 1 ) + " ELSE " + args.get( 2 ) + " END)";
        }
      }
      // COALESCE
      switch ( target ) {
        case FORMULA:
          return "COALESCE(" + String.join( "; ", args ) + ")";
        case MDX:
          // CoalesceEmpty takes the first that isn't empty, as COALESCE does.
          return "CoalesceEmpty(" + String.join( ", ", args ) + ")";
        default:
          return "COALESCE(" + String.join( ", ", args ) + ")";
      }
    }
  }

  // ------------------------------------------------------------------------------------------------
  // Reading

  private static final class Parser {
    final String s;
    int pos;

    Parser( String s ) {
      this.s = s;
    }

    void skipSpace() {
      while ( pos < s.length() && Character.isWhitespace( s.charAt( pos ) ) ) {
        pos++;
      }
    }

    boolean eat( String token ) {
      skipSpace();
      if ( s.startsWith( token, pos ) ) {
        pos += token.length();
        return true;
      }
      return false;
    }

    /** A word (AND, OR, NOT…), not the start of a longer one. */
    boolean eatWord( String word ) {
      skipSpace();
      int end = pos + word.length();
      if ( end <= s.length() && s.regionMatches( true, pos, word, 0, word.length() )
        && ( end == s.length() || !Character.isLetterOrDigit( s.charAt( end ) ) && s.charAt( end ) != '_' ) ) {
        pos = end;
        return true;
      }
      return false;
    }

    Node or() {
      Node left = and();
      while ( true ) {
        int at = pos;
        if ( eatWord( "OR" ) ) {
          left = new Binary( at, "OR", left, and() );
        } else {
          return left;
        }
      }
    }

    Node and() {
      Node left = not();
      while ( true ) {
        int at = pos;
        if ( eatWord( "AND" ) ) {
          left = new Binary( at, "AND", left, not() );
        } else {
          return left;
        }
      }
    }

    Node not() {
      skipSpace();
      int at = pos;
      if ( eatWord( "NOT" ) ) {
        return new Unary( at, "NOT", not() );
      }
      return comparison();
    }

    Node comparison() {
      Node left = additive();
      skipSpace();
      int at = pos;
      for ( String op : new String[] { "<>", "<=", ">=", "=", "<", ">" } ) {
        if ( eat( op ) ) {
          return new Binary( at, op, left, additive() );
        }
      }
      if ( eat( "!=" ) ) {
        throw new Problem( at, "write <> for \"is not\"" );
      }
      return left;
    }

    Node additive() {
      Node left = multiplicative();
      while ( true ) {
        skipSpace();
        int at = pos;
        if ( eat( "+" ) ) {
          left = new Binary( at, "+", left, multiplicative() );
        } else if ( eat( "-" ) ) {
          left = new Binary( at, "-", left, multiplicative() );
        } else {
          return left;
        }
      }
    }

    Node multiplicative() {
      Node left = unary();
      while ( true ) {
        skipSpace();
        int at = pos;
        if ( eat( "*" ) ) {
          left = new Binary( at, "*", left, unary() );
        } else if ( eat( "/" ) ) {
          left = new Binary( at, "/", left, unary() );
        } else {
          return left;
        }
      }
    }

    Node unary() {
      skipSpace();
      int at = pos;
      if ( eat( "-" ) ) {
        return new Unary( at, "-", unary() );
      }
      return primary();
    }

    Node primary() {
      skipSpace();
      int at = pos;
      if ( pos >= s.length() ) {
        throw new Problem( pos, "ends too soon: a value is missing" );
      }
      char c = s.charAt( pos );
      if ( c == '(' ) {
        pos++;
        Node inner = or();
        if ( !eat( ")" ) ) {
          throw new Problem( pos, "a \")\" is missing" );
        }
        return inner;
      }
      if ( c == '[' ) {
        int close = s.indexOf( ']', pos + 1 );
        if ( close < 0 ) {
          throw new Problem( at, "a \"]\" is missing" );
        }
        String name = s.substring( pos + 1, close ).trim();
        if ( name.isEmpty() ) {
          throw new Problem( at, "[] names nothing" );
        }
        pos = close + 1;
        return new Ref( at, name );
      }
      if ( c == '\'' ) {
        StringBuilder b = new StringBuilder();
        pos++;
        while ( true ) {
          if ( pos >= s.length() ) {
            throw new Problem( at, "text has no closing quote" );
          }
          char d = s.charAt( pos++ );
          if ( d == '\'' ) {
            if ( pos < s.length() && s.charAt( pos ) == '\'' ) {
              b.append( '\'' );
              pos++;
            } else {
              return new Text( at, b.toString() );
            }
          } else {
            b.append( d );
          }
        }
      }
      if ( c == '"' ) {
        throw new Problem( at, "put text in single quotes ('…'), and names in square brackets ([…])" );
      }
      if ( Character.isDigit( c ) || c == '.' ) {
        int start = pos;
        while ( pos < s.length() && ( Character.isDigit( s.charAt( pos ) ) || s.charAt( pos ) == '.' ) ) {
          pos++;
        }
        try {
          return new Num( at, new BigDecimal( s.substring( start, pos ) ) );
        } catch ( NumberFormatException e ) {
          throw new Problem( at, "\"" + s.substring( start, pos ) + "\" is not a number" );
        }
      }
      if ( Character.isLetter( c ) ) {
        int start = pos;
        while ( pos < s.length() && ( Character.isLetterOrDigit( s.charAt( pos ) ) || s.charAt( pos ) == '_' ) ) {
          pos++;
        }
        String word = s.substring( start, pos ).toUpperCase( Locale.ROOT );
        skipSpace();
        boolean called = pos < s.length() && s.charAt( pos ) == '(';
        if ( !called && ( "TRUE".equals( word ) || "FALSE".equals( word ) || "NULL".equals( word ) ) ) {
          return new Constant( at, word );
        }
        if ( !called ) {
          throw new Problem( at, "\"" + s.substring( start, pos ).trim() + "\" is not a value: put names in square brackets, such as ["
            + s.substring( start, pos ).trim() + "]" );
        }
        int arity;
        if ( "IF".equals( word ) ) {
          arity = 3;
        } else if ( "COALESCE".equals( word ) ) {
          arity = -2;
        } else {
          throw new Problem( at, "there is no function " + word + "; use IF or COALESCE" );
        }
        pos++; // (
        List<Node> args = new ArrayList<>();
        skipSpace();
        if ( !eat( ")" ) ) {
          do {
            args.add( or() );
          } while ( eat( "," ) );
          if ( !eat( ")" ) ) {
            throw new Problem( pos, "a \")\" is missing after the values of " + word );
          }
        }
        if ( arity > 0 && args.size() != arity ) {
          throw new Problem( at, word + " takes " + arity + " values (condition, then, else), not " + args.size() );
        }
        if ( arity < 0 && args.size() < -arity ) {
          throw new Problem( at, word + " takes at least " + -arity + " values" );
        }
        return new Call( at, word, args );
      }
      throw new Problem( at, "unexpected \"" + c + "\"" );
    }
  }
}
