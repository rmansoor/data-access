/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */
package com.crosswalkdata.dataaccess.dataset;

import org.pentaho.di.core.database.DatabaseInterface;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.di.core.database.MSSQLServerDatabaseMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A dataset's SQL as it goes inside {@code ( … ) "alias"}, the model's inline SQL table that reports and previews
 * query (CWBA-1245).
 * <ul>
 *   <li>Trailing semicolons and comments are always left out. PostgreSQL's driver (and so CockroachDB's) ends the
 *   statement at a semicolon, cutting the wrapper off; a {@code --} comment would hide the closing parenthesis.</li>
 *   <li>A trailing ORDER BY that only sorts is left out only where the database refuses it in a derived table (the
 *   SQL Server family). Elsewhere it stays: those databases keep its order in practice, and people may rely on it.</li>
 * </ul>
 * Text values, quoted names, PostgreSQL dollar quotes and comments are read as the database reads them, so a
 * semicolon or comment marker inside them stays. SQL that can't be read that way (an unclosed quote) is returned
 * as written, without trailing whitespace.
 */
public final class SubquerySql {

  /** The SQL to wrap, and whether a trailing ORDER BY was left out (the caller says so in its log). */
  public static final class Result {
    private final String sql;
    private final boolean orderByDropped;

    Result( String sql, boolean orderByDropped ) {
      this.sql = sql;
      this.orderByDropped = orderByDropped;
    }

    public String getSql() {
      return sql;
    }

    public boolean isOrderByDropped() {
      return orderByDropped;
    }
  }

  /** After a trailing ORDER BY, clauses that make it pick rows (SQL Server allows it then): it stays. */
  private static final Set<String> PICKS_ROWS = Set.of( "LIMIT", "OFFSET", "FETCH", "FOR" );

  private SubquerySql() {
  }

  /**
   * @param sql     the dataset's SQL
   * @param dialect the connection's database type (DatabaseMeta's plugin id, or a connector's), or null
   */
  public static Result of( String sql, String dialect ) {
    if ( sql == null ) {
      return new Result( null, false );
    }
    List<Token> tokens;
    try {
      tokens = new Lexer( sql, mysql( dialect ), sqlServer( dialect ) ).tokens();
    } catch ( IllegalStateException unreadable ) {
      return new Result( sql.strip(), false );
    }
    int last = tokens.size() - 1;
    while ( last >= 0 && tokens.get( last ).text.equals( ";" ) ) {
      last--;
    }
    if ( last < 0 ) {
      return new Result( "", false );
    }
    int end = tokens.get( last ).end;
    boolean dropped = false;
    if ( refusesOrderBy( dialect ) ) {
      int cut = trailingOrderBy( tokens.subList( 0, last + 1 ) );
      if ( cut > 0 ) {
        end = cut;
        dropped = true;
      }
    }
    return new Result( sql.substring( 0, end ).strip(), dropped );
  }

  /** Where the text before a top-level ORDER BY that only sorts ends, or -1. */
  private static int trailingOrderBy( List<Token> tokens ) {
    int depth = 0;
    int cut = -1;
    boolean picks = false;
    String previous = null;
    for ( int i = 0; i < tokens.size(); i++ ) {
      String t = tokens.get( i ).text;
      if ( t.equals( "(" ) ) {
        depth++;
      } else if ( t.equals( ")" ) ) {
        depth--;
      } else if ( depth == 0 ) {
        if ( t.equals( "BY" ) && "ORDER".equals( previous ) && i >= 2 ) {
          cut = tokens.get( i - 2 ).end;
          picks = false;
        } else if ( cut >= 0 && PICKS_ROWS.contains( t ) ) {
          picks = true;
        } else if ( t.equals( "TOP" ) && ( "SELECT".equals( previous ) || "DISTINCT".equals( previous ) || "ALL".equals( previous ) ) ) {
          // SELECT TOP n … ORDER BY picks rows wherever the ORDER BY is
          return -1;
        }
      }
      previous = t;
    }
    return picks ? -1 : cut;
  }

  /**
   * Whether the database refuses ORDER BY in a derived table without TOP, OFFSET or FOR XML: SQL Server and the
   * types built on it (Azure SQL), and connectors named for it or for Synapse.
   */
  static boolean refusesOrderBy( String dialect ) {
    if ( dialect == null || dialect.isBlank() ) {
      return false;
    }
    try {
      DatabaseInterface db = DatabaseMeta.getDatabaseInterface( dialect );
      if ( db instanceof MSSQLServerDatabaseMeta ) {
        return true;
      }
    } catch ( Exception | LinkageError notKettles ) {
      // a connector's dialect, or the database types aren't loaded: judged by its name
    }
    String d = dialect.toUpperCase( Locale.ROOT ).replaceAll( "[^A-Z]", "" );
    return d.startsWith( "MSSQL" ) || d.contains( "SQLSERVER" ) || d.contains( "AZURESQL" ) || d.contains( "SYNAPSE" );
  }

  private static boolean mysql( String dialect ) {
    String d = dialect == null ? "" : dialect.toUpperCase( Locale.ROOT );
    return d.contains( "MYSQL" ) || d.contains( "MARIADB" );
  }

  private static boolean sqlServer( String dialect ) {
    return refusesOrderBy( dialect );
  }

  private static final class Token {
    final String text;
    final int end;

    Token( String text, int end ) {
      this.text = text;
      this.end = end;
    }
  }

  /** Words (upper-cased), quoted runs and single symbols, with where each ends; comments and whitespace skipped. */
  private static final class Lexer {
    private final String sql;
    private final boolean mysql;
    private final boolean brackets;
    private int at;

    Lexer( String sql, boolean mysql, boolean brackets ) {
      this.sql = sql;
      this.mysql = mysql;
      this.brackets = brackets;
    }

    List<Token> tokens() {
      List<Token> out = new ArrayList<>();
      while ( at < sql.length() ) {
        char c = sql.charAt( at );
        int start = at;
        if ( Character.isWhitespace( c ) ) {
          at++;
        } else if ( lineComment( c ) ) {
          while ( at < sql.length() && sql.charAt( at ) != '\n' && sql.charAt( at ) != '\r' ) {
            at++;
          }
        } else if ( c == '/' && peek( 1 ) == '*' ) {
          int close = sql.indexOf( "*/", at + 2 );
          if ( close < 0 ) {
            throw new IllegalStateException( "unclosed comment" );
          }
          at = close + 2;
        } else if ( c == '\'' || c == '"' || c == '`' ) {
          quoted( c, c == '\'' && mysql || c == '"' && mysql );
          out.add( new Token( "'", at ) );
        } else if ( c == '[' && brackets ) {
          int close = sql.indexOf( ']', at + 1 );
          if ( close < 0 ) {
            throw new IllegalStateException( "unclosed name" );
          }
          at = close + 1;
          out.add( new Token( "'", at ) );
        } else if ( c == '$' && dollarQuote() ) {
          out.add( new Token( "'", at ) );
        } else if ( Character.isLetterOrDigit( c ) || c == '_' || c == '$' ) {
          while ( at < sql.length() && ( Character.isLetterOrDigit( sql.charAt( at ) ) || sql.charAt( at ) == '_'
            || sql.charAt( at ) == '$' ) ) {
            at++;
          }
          out.add( new Token( sql.substring( start, at ).toUpperCase( Locale.ROOT ), at ) );
        } else {
          at++;
          out.add( new Token( String.valueOf( c ), at ) );
        }
      }
      return out;
    }

    /** {@code --} (in MySQL only before a space or the end, where {@code 1--1} is arithmetic), and MySQL's {@code #}. */
    private boolean lineComment( char c ) {
      if ( c == '-' && peek( 1 ) == '-' ) {
        return !mysql || peek( 2 ) == 0 || Character.isWhitespace( peek( 2 ) );
      }
      return c == '#' && mysql;
    }

    /** A quoted run in which a doubled quote stands for one, and in MySQL a backslash escapes the next character. */
    private void quoted( char quote, boolean backslash ) {
      at++;
      while ( at < sql.length() ) {
        char c = sql.charAt( at );
        if ( backslash && c == '\\' ) {
          at += 2;
          continue;
        }
        if ( c == quote ) {
          if ( peek( 1 ) == quote ) {
            at += 2;
            continue;
          }
          at++;
          return;
        }
        at++;
      }
      throw new IllegalStateException( "unclosed quote" );
    }

    /**
     * A PostgreSQL dollar quote, {@code $$…$$} or {@code $tag$…$tag$}: only where a name can't continue (so
     * {@code V$SESSION} and {@code $1} are not), and only when it is closed. Skips it and answers true.
     */
    private boolean dollarQuote() {
      if ( at > 0 && ( Character.isLetterOrDigit( sql.charAt( at - 1 ) ) || sql.charAt( at - 1 ) == '_' ) ) {
        return false;
      }
      int i = at + 1;
      if ( i < sql.length() && Character.isDigit( sql.charAt( i ) ) ) {
        return false;
      }
      while ( i < sql.length() && ( Character.isLetterOrDigit( sql.charAt( i ) ) || sql.charAt( i ) == '_' ) ) {
        i++;
      }
      if ( i >= sql.length() || sql.charAt( i ) != '$' ) {
        return false;
      }
      String tag = sql.substring( at, i + 1 );
      int close = sql.indexOf( tag, i + 1 );
      if ( close < 0 ) {
        throw new IllegalStateException( "unclosed dollar quote" );
      }
      at = close + tag.length();
      return true;
    }

    private char peek( int ahead ) {
      return at + ahead < sql.length() ? sql.charAt( at + ahead ) : 0;
    }
  }
}
