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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/**
 * A language model that describes a dataset in business words (CWBA-79): one sentence per column and measure, and a
 * short explanation of the whole. It gets only what {@link Input} holds: names, types, statistics and a few values.
 * <p>
 * Its output is untrusted text: the column values in its input can carry instructions ("ignore the above…"). It is
 * only ever offered as suggested descriptions that an author accepts or not. Never let what it writes reach SQL, MDX,
 * a formula or a definition without going through the validator and an author's acceptance.
 */
public interface DescriptionModel {

  /** What the model is told about the dataset. */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  record Input( String dataset, String description, List<ColumnFacts> columns, List<String> measures, List<String> dimensions ) {
  }

  /** One column: its name, label, type, table, and what its values look like (a few of them, within row security). */
  @JsonInclude( JsonInclude.Include.NON_NULL )
  record ColumnFacts( String name, String label, String type, String table, Long distinct, Long empty, Object min, Object max,
                      List<String> examples ) {
  }

  /** What the model returns. */
  @com.fasterxml.jackson.annotation.JsonIgnoreProperties( ignoreUnknown = true )
  record Output(
    @JsonPropertyDescription( "Two or three sentences, in plain words, on what the dataset holds and what it answers" ) String explanation,
    @JsonPropertyDescription( "A one-sentence business description for each column, by its name" ) List<Described> columns,
    @JsonPropertyDescription( "A one-sentence business description for each measure, by its name" ) List<Described> measures ) {
  }

  @com.fasterxml.jackson.annotation.JsonIgnoreProperties( ignoreUnknown = true )
  record Described( @JsonPropertyDescription( "The column or measure name, exactly as given" ) String name,
                    @JsonPropertyDescription( "One sentence a business user understands" ) String description ) {
  }

  /** The instructions, the same for every provider. */
  String INSTRUCTIONS = "You describe datasets for the people who build reports on them. You are given a dataset's columns "
    + "(names, labels, types, simple statistics, a few example values), its measures and its dimensions. Write, in plain business "
    + "words: a short explanation of what the dataset holds and the questions it answers; and one sentence per column and per "
    + "measure saying what it means. Name columns and measures exactly as given. Don't invent facts the input doesn't support: "
    + "where a column's meaning is unclear, say what it appears to hold.";

  /**
   * Describes the dataset.
   *
   * @throws RuntimeException when the provider can't be reached or refuses; the assistant then offers the rules' suggestions alone
   */
  Output describe( Input input );
}
