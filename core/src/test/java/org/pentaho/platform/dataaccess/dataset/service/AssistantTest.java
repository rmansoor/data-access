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

package org.pentaho.platform.dataaccess.dataset.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.pentaho.di.core.plugins.DatabasePluginType;
import org.pentaho.di.core.plugins.PluginRegistry;
import org.pentaho.platform.dataaccess.dataset.DatasetDefinition;
import org.pentaho.platform.dataaccess.dataset.DatasetJson;
import org.pentaho.platform.dataaccess.dataset.DatasetValidator;
import org.pentaho.platform.dataaccess.dataset.LogCapture;
import org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings;
import org.pentaho.platform.dataaccess.dataset.assistant.ChatCompletionsModel;
import org.pentaho.platform.dataaccess.dataset.assistant.ClaudeDescriptionModel;
import org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel;
import org.pentaho.platform.dataaccess.dataset.assistant.Models;
import org.pentaho.platform.dataaccess.dataset.assistant.OnPremDescriptionModel;
import org.pentaho.platform.dataaccess.dataset.assistant.Suggestion;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CWBA-79: the modeling assistant. */
public class AssistantTest {

  private Connection db;
  private DatasetService service;
  private InMemoryModelPublisher published;
  private final AssistantSettings.InMemory settings = new AssistantSettings.InMemory();
  private final DatasetJson json = new DatasetJson();
  private final ObjectMapper mapper = new ObjectMapper();
  private boolean admin = true;
  private Viewer viewer = new Viewer( "admin", List.of( "Administrator" ), a -> null );
  /** What the stand-in model was told, and whether there is one. */
  private final AtomicReference<DescriptionModel.Input> told = new AtomicReference<>();
  private boolean withModel;
  /** What the stand-in model throws, if anything (CWBA-751). */
  private RuntimeException failWith;

  @BeforeClass
  public static void databaseTypes() throws Exception {
    PluginRegistry.addPluginType( DatabasePluginType.getInstance() );
    PluginRegistry.init( true );
  }

  @Before
  public void setUp() throws Exception {
    db = DriverManager.getConnection( "jdbc:hsqldb:mem:assist" + UUID.randomUUID(), "SA", "" );
    try ( Statement st = db.createStatement() ) {
      // Steel Wheels' shape: orders with their time ids, customers with their places, products with their lines.
      // As in SampleData: customers declare no key, so only the column's name says how orders find them.
      st.execute( "CREATE TABLE CUSTOMER_W_TER (CUSTOMERNUMBER INTEGER, CUSTOMERNAME VARCHAR(40), CITY VARCHAR(30), "
        + "STATE VARCHAR(30), COUNTRY VARCHAR(30), TERRITORY VARCHAR(10))" );
      st.execute( "CREATE TABLE PRODUCTS (PRODUCTCODE VARCHAR(10) PRIMARY KEY, PRODUCTNAME VARCHAR(40), PRODUCTLINE VARCHAR(20))" );
      st.execute( "CREATE TABLE ORDERFACT (ORDERNUMBER INTEGER, CUSTOMERNUMBER INTEGER, PRODUCTCODE VARCHAR(10), QUANTITYORDERED INTEGER, "
        + "PRICEEACH DECIMAL(10,2), TOTALPRICE DECIMAL(10,2), STATUS VARCHAR(15), YEAR_ID INTEGER, QTR_ID INTEGER, MONTH_ID INTEGER, "
        + "FOREIGN KEY (PRODUCTCODE) REFERENCES PRODUCTS (PRODUCTCODE))" );
      st.execute( "INSERT INTO CUSTOMER_W_TER VALUES (1, 'Atelier', 'Nantes', NULL, 'France', 'EMEA'), (2, 'Signal', 'NYC', 'NY', 'USA', 'NA')" );
      st.execute( "INSERT INTO PRODUCTS VALUES ('S10', 'Mustang', 'Classic Cars'), ('S24', 'Spitfire', 'Planes')" );
      st.execute( "INSERT INTO ORDERFACT VALUES (10, 1, 'S10', 30, 95.70, 2871.00, 'Shipped', 2004, 1, 2), "
        + "(11, 2, 'S24', 34, 81.35, 2765.90, 'Shipped', 2004, 2, 5), (12, 2, 'S10', 41, 94.74, 3884.34, 'On Hold', 2005, 1, 1)" );
    }
    TablesSourceAdapter tables = new TablesSourceAdapter( TestConnections.pooled( db, "SampleData" ), SourceLimits.standard() );
    published = new InMemoryModelPublisher();
    service = new DatasetService( new InMemoryDatasetStore(), new DatasetPermissions() {
      @Override
      public boolean canView() {
        return true;
      }

      @Override
      public boolean canManage() {
        return true;
      }

      @Override
      public boolean canAdminister() {
        return admin;
      }

      @Override
      public Viewer viewer() {
        return viewer;
      }
    }, () -> "admin", new InMemoryDatasetSharing( () -> "admin", List::of ),
      new SourceAdapters( new ArrayList<>( List.of( tables ) ) ).withPublisher( published ).withConnections( TestConnections.pooled( db, "SampleData" ) )
        .withAssistant( settings ).withModels( s -> !withModel ? null : input -> {
          if ( failWith != null ) {
            throw failWith;
          }
          told.set( input );
          return new DescriptionModel.Output( "Orders of model cars and planes, by customer, product and time.",
            List.of( new DescriptionModel.Described( "status", "Where the order stands: shipped, on hold, cancelled." ),
              new DescriptionModel.Described( "nope", "Not a column" ) ),
            List.of( new DescriptionModel.Described( "Totalprice", "What customers paid, summed." ) ) );
        } ) );
  }

  @After
  public void tearDown() throws Exception {
    try ( Statement st = db.createStatement() ) {
      st.execute( "SHUTDOWN" );
    }
  }

  private static String col( String name, String table, String source, String type ) {
    return "{\"name\":\"" + name + "\",\"table\":\"" + table + "\",\"sourceName\":\"" + source + "\",\"type\":\"" + type + "\"}";
  }

  /** The three tables, every column kept, no joins and no model yet: what a new dataset looks like. */
  private DatasetDefinition orders() {
    return json.read( "{\"schemaVersion\":1,\"id\":\"orders\",\"name\":\"Orders\",\"source\":{\"type\":\"TABLES\",\"connection\":\"SampleData\","
      + "\"tables\":[\"ORDERFACT\",\"CUSTOMER_W_TER\",\"PRODUCTS\"]},\"columns\":["
      + String.join( ",", col( "ordernumber", "ORDERFACT", "ORDERNUMBER", "INTEGER" ), col( "quantity", "ORDERFACT", "QUANTITYORDERED", "INTEGER" ),
      col( "priceeach", "ORDERFACT", "PRICEEACH", "DECIMAL" ), col( "totalprice", "ORDERFACT", "TOTALPRICE", "DECIMAL" ),
      col( "status", "ORDERFACT", "STATUS", "STRING" ), col( "year", "ORDERFACT", "YEAR_ID", "INTEGER" ), col( "quarter", "ORDERFACT", "QTR_ID", "INTEGER" ),
      col( "month", "ORDERFACT", "MONTH_ID", "INTEGER" ), col( "customer", "CUSTOMER_W_TER", "CUSTOMERNAME", "STRING" ),
      col( "city", "CUSTOMER_W_TER", "CITY", "STRING" ), col( "state", "CUSTOMER_W_TER", "STATE", "STRING" ),
      col( "country", "CUSTOMER_W_TER", "COUNTRY", "STRING" ), col( "territory", "CUSTOMER_W_TER", "TERRITORY", "STRING" ),
      col( "productline", "PRODUCTS", "PRODUCTLINE", "STRING" ) ) + "]}" );
  }

  /** Accepts a suggestion, as the console does. */
  private static void accept( DatasetDefinition d, Suggestion s ) {
    JsonNode c = s.getChange();
    DatasetJson j = new DatasetJson();
    if ( d.getModel() == null ) {
      d.setModel( new DatasetDefinition.Model() );
    }
    switch ( s.getKind() ) {
      case MEASURE:
        d.getModel().getMeasures().add( j.read( "{\"schemaVersion\":1,\"name\":\"x\",\"model\":{\"measures\":[" + c.get( "measure" ) + "]}}" )
          .getModel().getMeasures().get( 0 ) );
        break;
      case HIERARCHY:
        d.getModel().getDimensions().add( j.read( "{\"schemaVersion\":1,\"name\":\"x\",\"model\":{\"dimensions\":[" + c.get( "dimension" ) + "]}}" )
          .getModel().getDimensions().get( 0 ) );
        break;
      case JOIN:
        d.getRelationships().add( j.read( "{\"schemaVersion\":1,\"name\":\"x\",\"relationships\":[" + c.get( "relationship" ) + "]}" )
          .getRelationships().get( 0 ) );
        break;
      default:
        break;
    }
  }

  @Test
  public void onSteelWheelsAcceptingTheSuggestionsGivesAModelThatPublishes() {
    service.create( orders() );
    DatasetService.Suggestions s = service.suggestions( "orders", null );
    assertEquals( AssistantSettings.Provider.NONE, s.getProvider() );
    assertFalse( "nothing leaves the server without a model", s.isSentData() );
    List<String> titles = s.getSuggestions().stream().map( Suggestion::getTitle ).collect( Collectors.toList() );
    assertTrue( titles.toString(), titles.containsAll( List.of(
      "Measure Quantityordered (sum of Quantityordered)", "Measure Priceeach (average of Priceeach)", "Measure Totalprice (sum of Totalprice)",
      "Time dimension Time: Year › Quarter › Month", "Dimension Geography: Territory › Country › State › City",
      "Dimension Status", "Dimension Customername", "Dimension Productline",
      "Join ORDERFACT to CUSTOMER_W_TER on CUSTOMERNUMBER", "Join ORDERFACT to PRODUCTS on PRODUCTCODE" ) ) );
    assertEquals( List.of( "The database declares this key", "Both tables have a CUSTOMERNUMBER column" ), s.getSuggestions().stream()
      .filter( x -> x.getKind() == Suggestion.Kind.JOIN ).map( Suggestion::getReason ).collect( Collectors.toList() ) );
    // Identifiers aren't totals.
    assertTrue( titles.toString(), titles.stream().noneMatch( t -> t.contains( "Ordernumber" ) ) );

    // Accept them all: a valid model, published as is.
    DatasetDefinition d = service.get( "orders" ).getDefinition();
    s.getSuggestions().forEach( x -> accept( d, x ) );
    assertEquals( List.of(), new DatasetValidator().validate( d ) );
    service.update( "orders", d, service.get( "orders" ).getVersion() );
    DatasetService.Published p = service.publish( "orders", service.get( "orders" ).getVersion() );
    assertTrue( p.isAnalysis() );
    assertNotNull( published.catalogs.get( "Orders" ) );
    assertTrue( published.catalogs.get( "Orders" ), published.catalogs.get( "Orders" ).contains( "type=\"TimeDimension\"" ) );

    // With the model accepted, nothing more to suggest for it.
    List<String> again = service.suggestions( "orders", null ).getSuggestions().stream().map( Suggestion::getTitle ).collect( Collectors.toList() );
    assertEquals( List.of(), again );
  }

  @Test
  public void turnedOffTheAssistantIsGoneFromTheApi() {
    service.create( orders() );
    AssistantSettings off = new AssistantSettings();
    off.setEnabled( false );
    service.setAssistantSettings( off );
    assertFalse( service.assistantSettings().isEnabled() );
    try {
      service.suggestions( "orders", null );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.NOT_FOUND, e.getCode() );
    }
  }

  @Test
  public void onlyAdministratorsChangeItAndTheKeyIsNeverShown() throws Exception {
    AssistantSettings claude = new AssistantSettings();
    claude.setProvider( AssistantSettings.Provider.CLAUDE );
    claude.setApiKey( "sk-ant-secret" );
    AssistantSettings.View view = service.setAssistantSettings( claude );
    assertTrue( view.isApiKeySet() );
    assertTrue( view.isSendsData() );
    assertEquals( AssistantSettings.DEFAULT_CLAUDE_MODEL, view.getModel() );
    assertFalse( mapper.writeValueAsString( view ), mapper.writeValueAsString( view ).contains( "sk-ant-secret" ) );
    // A key left out keeps the saved one; an empty one removes it.
    AssistantSettings again = new AssistantSettings();
    again.setProvider( AssistantSettings.Provider.CLAUDE );
    assertTrue( service.setAssistantSettings( again ).isApiKeySet() );
    again.setApiKey( "" );
    assertFalse( service.setAssistantSettings( again ).isApiKeySet() );
    AssistantSettings onPrem = new AssistantSettings();
    onPrem.setProvider( AssistantSettings.Provider.ON_PREM );
    onPrem.setEndpoint( "llm.internal" );
    try {
      service.setAssistantSettings( onPrem );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( "endpoint", e.getPath() );
    }
    admin = false;
    try {
      service.setAssistantSettings( new AssistantSettings() );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
  }

  @Test
  public void aModelDescribesFromWhatTheCallerMaySee() {
    DatasetDefinition d = orders();
    // Only Atelier's rows for this person.
    d.setRelationships( new ArrayList<>( json.read( "{\"schemaVersion\":1,\"name\":\"x\",\"relationships\":[{\"fromTable\":\"ORDERFACT\","
      + "\"fromColumn\":\"CUSTOMERNUMBER\",\"toTable\":\"CUSTOMER_W_TER\",\"toColumn\":\"CUSTOMERNUMBER\",\"joinType\":\"INNER\","
      + "\"cardinality\":\"MANY_TO_ONE\"},{\"fromTable\":\"ORDERFACT\",\"fromColumn\":\"PRODUCTCODE\",\"toTable\":\"PRODUCTS\","
      + "\"toColumn\":\"PRODUCTCODE\",\"joinType\":\"INNER\",\"cardinality\":\"MANY_TO_ONE\"}]}" ).getRelationships() ) );
    d.setSecurity( json.read( "{\"schemaVersion\":1,\"name\":\"x\",\"security\":{\"rules\":[{\"role\":\"France\",\"column\":\"country\","
      + "\"values\":[\"France\"]}]}}" ).getSecurity() );
    service.create( d );
    viewer = new Viewer( "pat", List.of( "France" ), a -> null );
    withModel = true;
    AssistantSettings onPrem = new AssistantSettings();
    onPrem.setProvider( AssistantSettings.Provider.ON_PREM );
    onPrem.setEndpoint( "http://llm.internal/v1" );
    service.setAssistantSettings( onPrem );

    DatasetService.Suggestions s = service.suggestions( "orders", null );
    assertEquals( AssistantSettings.Provider.ON_PREM, s.getProvider() );
    assertFalse( "an endpoint on the customer's network", s.isSentData() );
    assertEquals( "Orders of model cars and planes, by customer, product and time.", s.getExplanation() );
    List<String> described = s.getSuggestions().stream().filter( x -> x.getKind() == Suggestion.Kind.DESCRIPTION )
      .map( x -> x.getChange().toString() ).collect( Collectors.toList() );
    // A name the model made up is dropped.
    assertEquals( List.of( "{\"column\":\"status\",\"description\":\"Where the order stands: shipped, on hold, cancelled.\"}",
      "{\"measure\":\"Totalprice\",\"description\":\"What customers paid, summed.\"}" ), described );

    DescriptionModel.Input in = told.get();
    DescriptionModel.ColumnFacts customer = in.columns().stream().filter( c -> c.name().equals( "customer" ) ).findFirst().get();
    assertEquals( "only the rows the person may see", List.of( "Atelier" ), customer.examples() );
    assertNull( "raw statistics aren't sent for a dataset with row rules", customer.distinct() );
  }

  @Test
  public void theOnPremEndpointIsAnOpenAiCompatibleChat() throws Exception {
    HttpServer server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    AtomicReference<String> asked = new AtomicReference<>();
    server.createContext( "/v1/chat/completions", ex -> {
      asked.set( new String( ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 ) );
      byte[] answer = ( "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":"
        + mapper.writeValueAsString( "{\"explanation\":\"Sales.\",\"columns\":[{\"name\":\"status\",\"description\":\"Order state\"}],"
        + "\"measures\":[],\"extra\":1}" ) + "}}]}" ).getBytes( StandardCharsets.UTF_8 );
      ex.sendResponseHeaders( 200, answer.length );
      ex.getResponseBody().write( answer );
      ex.close();
    } );
    server.start();
    try {
      DescriptionModel model = new OnPremDescriptionModel( "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/", "llama3", null );
      DescriptionModel.Output out = model.describe( new DescriptionModel.Input( "Orders", null, List.of(), List.of(), List.of() ) );
      assertEquals( "Sales.", out.explanation() );
      assertEquals( "Order state", out.columns().get( 0 ).description() );
      JsonNode request = mapper.readTree( asked.get() );
      assertEquals( "llama3", request.get( "model" ).asText() );
      assertEquals( "json_object", request.get( "response_format" ).get( "type" ).asText() );
    } finally {
      server.stop( 0 );
    }
  }

  @Test
  public void openAiAzureAndGeminiAreSavedLikeClaudeAndSendData() throws Exception {
    AssistantSettings openAi = new AssistantSettings();
    openAi.setProvider( AssistantSettings.Provider.OPENAI );
    openAi.setModel( "gpt-test" );
    openAi.setApiKey( "test-openai-key" );
    AssistantSettings.View v = service.setAssistantSettings( openAi );
    assertTrue( v.isApiKeySet() );
    assertTrue( "OpenAI is outside the customer's network", v.isSendsData() );
    assertFalse( mapper.writeValueAsString( v ).contains( "test-openai-key" ) );

    // Switching provider doesn't hand the saved key to the next one.
    AssistantSettings gemini = new AssistantSettings();
    gemini.setProvider( AssistantSettings.Provider.GEMINI );
    gemini.setModel( "gemini-test" );
    v = service.setAssistantSettings( gemini );
    assertFalse( v.isApiKeySet() );
    assertTrue( v.isSendsData() );

    AssistantSettings azure = new AssistantSettings();
    azure.setProvider( AssistantSettings.Provider.AZURE_OPENAI );
    azure.setEndpoint( "http://sales.openai.azure.com" );
    azure.setDeployment( "sales-gpt" );
    azure.setApiVersion( "2024-10-21" );
    try {
      service.setAssistantSettings( azure );
      fail( "Azure is https only" );
    } catch ( DatasetApiException e ) {
      assertEquals( "endpoint", e.getPath() );
    }
    azure.setEndpoint( "https://sales.openai.azure.com" );
    azure.setDeployment( "sales/../gpt" );
    try {
      service.setAssistantSettings( azure );
      fail( "a deployment is a name, not a path" );
    } catch ( DatasetApiException e ) {
      assertEquals( "deployment", e.getPath() );
    }
    azure.setDeployment( "sales-gpt" );
    azure.setApiKey( "test-azure-key" );
    v = service.setAssistantSettings( azure );
    assertEquals( "sales-gpt", v.getDeployment() );
    assertEquals( "2024-10-21", v.getApiVersion() );
    assertTrue( v.isSendsData() );
    assertEquals( "test-azure-key", settings.get().getApiKey() );
  }

  @Test
  public void onPremSettingsSavedBeforeKeepWorking() throws Exception {
    // As saved before CWBA-751.
    AssistantSettings old = mapper.readValue( "{\"enabled\":true,\"provider\":\"ON_PREM\",\"model\":\"llama3\","
      + "\"endpoint\":\"http://llm.internal/v1\"}", AssistantSettings.class );
    settings.set( old );
    AssistantSettings.View v = service.assistantSettings();
    assertEquals( AssistantSettings.Provider.ON_PREM, v.getProvider() );
    assertFalse( "an endpoint on the customer's network", v.isSendsData() );
    assertTrue( new SourceAdapters( new ArrayList<>() ).model( settings.get() ) instanceof OnPremDescriptionModel );
    // Saved again unchanged, its key stays.
    AssistantSettings withKey = settings.get();
    withKey.setApiKey( "test-local-key" );
    settings.set( withKey );
    AssistantSettings again = mapper.readValue( "{\"enabled\":true,\"provider\":\"ON_PREM\",\"model\":\"llama3\","
      + "\"endpoint\":\"http://llm.internal/v1\"}", AssistantSettings.class );
    assertTrue( service.setAssistantSettings( again ).isApiKeySet() );
  }

  @Test
  public void theTestButtonMakesOneCallAndGivesTheProvidersError() {
    AssistantSettings openAi = new AssistantSettings();
    openAi.setProvider( AssistantSettings.Provider.OPENAI );
    openAi.setModel( "gpt-test" );
    openAi.setApiKey( "test-openai-key" );

    withModel = false;
    DatasetService.AssistantTest t = service.testAssistant( openAi );
    assertFalse( t.isOk() );
    assertTrue( t.getError(), t.getError().startsWith( "The language model isn't set up completely" ) );

    withModel = true;
    t = service.testAssistant( openAi );
    assertTrue( t.isOk() );
    assertNull( t.getError() );
    assertEquals( "Connection test", told.get().dataset() );
    assertEquals( "nothing saved", AssistantSettings.Provider.NONE, settings.get().getProvider() );

    failWith = new IllegalStateException( "OpenAI answered 429: Rate limit reached" );
    t = service.testAssistant( openAi );
    assertFalse( t.isOk() );
    assertEquals( "OpenAI answered 429: Rate limit reached", t.getError() );

    admin = false;
    try {
      service.testAssistant( openAi );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
    }
  }

  @Test
  public void eachProviderSaysWhatItStillNeeds() {
    AssistantSettings azure = new AssistantSettings();
    azure.setProvider( AssistantSettings.Provider.AZURE_OPENAI );
    azure.setEndpoint( "https://sales.openai.azure.com" );
    DatasetService.AssistantTest t = service.testAssistant( azure );
    assertEquals( "The language model isn't set up completely (no API key, no deployment, no API version)", t.getError() );
    AssistantSettings gemini = new AssistantSettings();
    gemini.setProvider( AssistantSettings.Provider.GEMINI );
    gemini.setApiKey( "test-gemini-key" );
    assertEquals( "The language model isn't set up completely (no model)", service.testAssistant( gemini ).getError() );
  }

  @Test
  public void theClaudeClientBuildsOnThePlatformsJackson() {
    // The SDK checks its Jackson at build time: the platform's 2.18 must do.
    assertNotNull( new ClaudeDescriptionModel( "sk-ant-test", null ) );
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-811: keys pasted with more than the key are refused, and no error or log line quotes a key.
  // Every key here is made up.

  private static AssistantSettings openAi( String key ) {
    AssistantSettings s = new AssistantSettings();
    s.setProvider( AssistantSettings.Provider.OPENAI );
    s.setModel( "gpt-test" );
    s.setApiKey( key );
    return s;
  }

  private static void assertNoPieceOf( String key, String text ) {
    for ( String piece : key.split( "[\\s\\p{Cntrl}\\u00a0]+" ) ) {
      // pieces as long as safeMessage takes out; shorter ones ("key:") can be ordinary words
      if ( piece.length() >= 8 ) {
        assertFalse( "quotes '" + piece + "': " + text, text.contains( piece ) );
      }
    }
  }

  @Test
  public void aKeyWithSpacesOrLineBreaksIsRefusedOnSaveAndTestWithoutEchoingIt() {
    for ( String pasted : new String[] { "fake-key one-0123456789", "fake-key-line-one\nfake-key-line-two",
      "Your key:\r\nfake-key-0123456789", "fake\tkey-0123456789", "fake-key\u00a0nbsp-0123456789", "fake-key\u0007bell-0123" } ) {
      for ( boolean save : new boolean[] { true, false } ) {
        try {
          if ( save ) {
            service.setAssistantSettings( openAi( pasted ) );
          } else {
            service.testAssistant( openAi( pasted ) );
          }
          fail( "accepted " + pasted.replaceAll( "\\p{Cntrl}", "?" ) );
        } catch ( DatasetApiException e ) {
          assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
          assertEquals( Models.NOT_A_KEY, e.getMessage() );
          assertNoPieceOf( pasted, e.getMessage() + e.getProblems() );
        }
      }
      withModel = true;
      assertNull( "no call was made", told.get() );
    }
    assertEquals( "nothing saved", AssistantSettings.Provider.NONE, settings.get().getProvider() );
    assertNull( settings.get().getApiKey() );
  }

  @Test
  public void aKeyIsSavedTrimmed() {
    service.setAssistantSettings( openAi( "  fake-key-0123456789 \n" ) );
    assertEquals( "fake-key-0123456789", settings.get().getApiKey() );
  }

  @Test
  public void theTestButtonNeverEchoesTheKeyInItsErrorOrTheLog() {
    String key = "fake-key-0123456789";
    withModel = true;
    try ( LogCapture log = new LogCapture( "org.pentaho" ) ) {
      // a provider quoting the key back, with and without "Bearer"
      failWith = new IllegalStateException( "OpenAI answered 401: Incorrect API key provided: " + key );
      String error = service.testAssistant( openAi( key ) ).getError();
      assertEquals( "OpenAI answered 401: Incorrect API key provided: [key]", error );
      failWith = new IllegalStateException( "rejected Authorization: Bearer some-other-token-value" );
      assertEquals( "rejected Authorization: Bearer [key]", service.testAssistant( openAi( key ) ).getError() );
      // the HTTP client refusing a header: its text quotes the value, so only a fixed text is shown
      failWith = new IllegalArgumentException( "invalid header value for header Authorization: Bearer " + key );
      error = service.testAssistant( openAi( key ) ).getError();
      assertTrue( error, error.startsWith( "The request couldn't be sent: the API key has characters" ) );
      assertNoPieceOf( key, error );
      assertFalse( log.lines().isEmpty() );
      assertNoPieceOf( key, String.join( "\n", log.lines() ) );
    }
  }

  @Test
  public void suggestionsNeverEchoTheKeyInWarningsOrTheLog() {
    String key = "fake-key-0123456789";
    service.create( orders() );
    service.setAssistantSettings( openAi( key ) );
    withModel = true;
    try ( LogCapture log = new LogCapture( "org.pentaho" ) ) {
      failWith = new IllegalStateException( "OpenAI answered 401: Incorrect API key provided: " + key,
        new IllegalArgumentException( "invalid header value: Bearer " + key ) );
      DatasetService.Suggestions s = service.suggestions( "orders", null );
      assertTrue( s.getWarnings().toString(), s.getWarnings().contains(
        "The language model couldn't describe the dataset: OpenAI answered 401: Incorrect API key provided: [key]" ) );
      assertNoPieceOf( key, s.getWarnings().toString() );
      String logged = String.join( "\n", log.lines() );
      assertTrue( logged, logged.contains( "failed for dataset orders" ) );
      assertNoPieceOf( key, logged );
    }
  }

  @Test
  public void aKeyALineBreakSlippedIntoFailsWithoutQuotingIt() {
    // a key saved before this check: the JDK refuses the header before any request is sent, and quotes it
    String key = "fake-key-line-one\nfake-key-line-two";
    try {
      ChatCompletionsModel.openAi( "http://127.0.0.1:9/v1", key, "gpt-test" ).describe( Models.TEST_INPUT );
      fail();
    } catch ( RuntimeException e ) {
      String safe = Models.safeMessage( e, key );
      assertTrue( safe, safe.startsWith( "The request couldn't be sent" ) );
      assertNoPieceOf( key, safe );
    }
  }

  @Test
  public void whatLooksLikeAKey() {
    assertTrue( Models.looksLikeKey( "sk-proj-AbC_123.xyz" ) );
    for ( String bad : new String[] { null, "", "a b", "a\nb", "a\rb", "a\tb", "a\u00a0b", "a\u2028b", "a\u0000b" } ) {
      assertFalse( String.valueOf( bad ), Models.looksLikeKey( bad ) );
    }
  }
}
