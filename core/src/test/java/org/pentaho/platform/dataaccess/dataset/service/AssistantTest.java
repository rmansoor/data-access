/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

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
import org.pentaho.platform.dataaccess.dataset.ai.AiProviders;
import org.pentaho.platform.dataaccess.dataset.assistant.AssistantSettings;
import org.pentaho.platform.dataaccess.dataset.assistant.DescriptionModel;
import org.pentaho.platform.dataaccess.dataset.assistant.Models;
import org.pentaho.platform.dataaccess.dataset.assistant.SharedModel;
import org.pentaho.platform.dataaccess.dataset.assistant.Suggestion;
import org.pentaho.platform.dataaccess.dataset.model.InMemoryModelPublisher;
import org.pentaho.platform.dataaccess.dataset.source.SourceAdapters;
import org.pentaho.platform.dataaccess.dataset.source.SourceLimits;
import org.pentaho.platform.dataaccess.dataset.source.TablesSourceAdapter;
import org.pentaho.platform.dataaccess.dataset.source.TestConnections;
import org.pentaho.studio.common.ai.AiSettings;
import org.pentaho.studio.common.ai.ChatProvider;
import org.pentaho.studio.common.ai.Providers;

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

/** CWBA-79: the modeling assistant; since CWBA-968 on the AI provider shared by all assistants (CWBA-969). */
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
  /** The shared AI provider setting, its audit lines, and the provider the Test button calls. */
  private final AiProviders.InMemory shared = new AiProviders.InMemory();
  private final List<String> audit = new ArrayList<>();
  private ChatProvider testProvider;
  private AiProviders ai;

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
    ai = new AiProviders( shared, List.of(), st -> testProvider != null ? testProvider : Providers.open( st ), audit::add, () -> 1000L );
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
        .withAssistant( settings ).withAi( ai ).withModels( s -> !withModel || !s.ready() ? null : input -> {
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

  private static AiSettings openAi( String key ) {
    return new AiSettings( "openai", "gpt-test", "", "", "", key, "admin", 1L );
  }

  private JsonNode change( String json ) throws Exception {
    return mapper.readTree( json );
  }

  @Test
  public void turnedOffTheAssistantIsGoneFromTheApi() {
    service.create( orders() );
    service.setAssistantEnabled( false );
    assertFalse( service.assistantSettings().isEnabled() );
    try {
      service.suggestions( "orders", null );
      fail();
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.NOT_FOUND, e.getCode() );
    }
    service.setAssistantEnabled( true );
    assertTrue( service.assistantSettings().isEnabled() );
  }

  @Test
  public void theAssistantShowsTheSharedProviderAndNeverAKey() throws Exception {
    AssistantSettings.View none = service.assistantSettings();
    assertEquals( AssistantSettings.Provider.NONE, none.getProvider() );
    assertFalse( none.isApiKeySet() );
    assertFalse( none.isSendsData() );

    shared.write( openAi( "test-openai-key-0123" ) );
    AssistantSettings.View v = service.assistantSettings();
    assertEquals( AssistantSettings.Provider.OPENAI, v.getProvider() );
    assertEquals( "OpenAI", v.getProviderLabel() );
    assertEquals( "gpt-test", v.getModel() );
    assertTrue( v.isApiKeySet() );
    assertTrue( "OpenAI is outside the customer's network", v.isSendsData() );
    assertFalse( mapper.writeValueAsString( v ).contains( "test-openai-key" ) );

    shared.write( new AiSettings( "bedrock", "anthropic.claude-test", "", "", "", "secret-access-key-0123", "admin", 1L, "us-east-1",
      "AKIAEXAMPLEEXAMPLE12", "" ) );
    v = service.assistantSettings();
    assertEquals( AssistantSettings.Provider.BEDROCK, v.getProvider() );
    assertEquals( "AWS Bedrock", v.getProviderLabel() );
    assertTrue( v.isSendsData() );
    String shown = mapper.writeValueAsString( v );
    assertFalse( shown, shown.contains( "secret-access-key" ) || shown.contains( "AKIA" ) || shown.contains( "us-east-1" ) );

    shared.write( new AiSettings( "azure-openai", "", "https://sales.openai.azure.com", "sales-gpt", "2024-10-21", "test-azure-key", "admin",
      1L ) );
    v = service.assistantSettings();
    assertEquals( AssistantSettings.Provider.AZURE_OPENAI, v.getProvider() );
    assertEquals( "the deployment is the model", "sales-gpt", v.getModel() );
    assertFalse( mapper.writeValueAsString( v ).contains( "sales.openai.azure.com" ) );

    // A provider not set up completely is none, for the assistant.
    shared.write( new AiSettings( "gemini", "gemini-test", "", "", "", "", "admin", 1L ) );
    assertEquals( AssistantSettings.Provider.NONE, service.assistantSettings().getProvider() );
  }

  @Test
  public void onlyAdministratorsSeeChangeOrTestTheProviderOrTurnTheAssistantOnOrOff() throws Exception {
    admin = false;
    for ( Runnable r : new Runnable[] { () -> service.setAssistantEnabled( false ), () -> service.aiProviders(),
      () -> service.setAiProviders( mapper.createObjectNode().put( "provider", "claude" ) ),
      () -> service.testAiProviders( mapper.createObjectNode() ) } ) {
      try {
        r.run();
        fail();
      } catch ( DatasetApiException e ) {
        assertEquals( DatasetApiException.Code.FORBIDDEN, e.getCode() );
      }
    }
    assertEquals( "nothing saved", List.of(), audit );
    assertTrue( "the assistant itself is still on for its users", service.assistantSettings().isEnabled() );
  }

  @Test
  public void administratorsSaveTheProviderAndTheKeyIsNeverShownOrLogged() throws Exception {
    try ( LogCapture log = new LogCapture( "org.pentaho" ) ) {
      java.util.Map<String, Object> v = service.setAiProviders( change( "{\"provider\":\"openai\",\"model\":\"gpt-test\",\"apiKey\":\"test-openai-key-0123\"}" ) );
      assertEquals( "openai", v.get( "provider" ) );
      assertEquals( true, v.get( "keySaved" ) );
      assertEquals( true, v.get( "ready" ) );
      assertFalse( mapper.writeValueAsString( v ).contains( "test-openai-key" ) );
      assertEquals( "test-openai-key-0123", shared.read().apiKey() );
      assertEquals( "admin", shared.read().updatedBy() );
      // A key left out is kept for the same provider; another provider doesn't get it.
      service.setAiProviders( change( "{\"model\":\"gpt-other\"}" ) );
      assertEquals( "test-openai-key-0123", shared.read().apiKey() );
      v = service.setAiProviders( change( "{\"provider\":\"gemini\",\"model\":\"gemini-test\"}" ) );
      assertEquals( false, v.get( "keySaved" ) );
      assertEquals( List.of( "apiKey" ), v.get( "missing" ) );
      assertEquals( "", shared.read().apiKey() );
      assertNoPieceOf( "test-openai-key-0123", String.join( "\n", log.lines() ) + audit );
    }
    assertEquals( List.of( "ai-providers save by=\"admin\" provider=openai model=\"gpt-test\" key=changed result=ok",
      "ai-providers save by=\"admin\" provider=openai model=\"gpt-other\" key=kept result=ok",
      "ai-providers save by=\"admin\" provider=gemini model=\"gemini-test\" key=cleared result=ok" ), audit );
    try {
      service.setAiProviders( change( "{\"provider\":\"azure-openai\",\"endpoint\":\"http://sales.openai.azure.com\"}" ) );
      fail( "Azure is https only" );
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
      assertEquals( "The endpoint must be an https:// address.", e.getMessage() );
    }
    try {
      service.setAiProviders( change( "{\"provider\":\"openai\",\"apiKey\":\"fake-key one-0123456789\"}" ) );
      fail( "a key with a space" );
    } catch ( DatasetApiException e ) {
      assertEquals( DatasetApiException.Code.VALIDATION_FAILED, e.getCode() );
      assertNoPieceOf( "fake-key one-0123456789", e.getMessage() );
    }
    assertEquals( "gemini", shared.read().provider() );
  }

  @Test
  public void theTestButtonMakesOneCallSavesNothingAndNeverEchoesTheKey() throws Exception {
    List<org.pentaho.studio.common.ai.Chat.Request> calls = new ArrayList<>();
    testProvider = new ChatProvider() {
      @Override
      public String id() {
        return "openai";
      }

      @Override
      public org.pentaho.studio.common.ai.Chat.Reply chat( org.pentaho.studio.common.ai.Chat.Request r ) {
        calls.add( r );
        if ( failWith != null ) {
          throw failWith;
        }
        return new org.pentaho.studio.common.ai.Chat.Reply( new org.pentaho.studio.common.ai.Chat.Assistant(
          List.of( org.pentaho.studio.common.ai.Chat.Block.text( "OK" ) ), "openai", null ), org.pentaho.studio.common.ai.Chat.Stop.END,
          null );
      }
    };
    AiProviders.Test t = service.testAiProviders( change( "{\"provider\":\"gemini\"}" ) );
    assertFalse( t.ok() );
    assertEquals( "Not set up completely: model, apiKey missing.", t.error() );
    assertEquals( "no call for a provider not set up", 0, calls.size() );

    String key = "test-openai-key-0123456789";
    t = service.testAiProviders( change( "{\"provider\":\"openai\",\"model\":\"gpt-test\",\"apiKey\":\"" + key + "\"}" ) );
    assertTrue( t.ok() );
    assertNull( t.error() );
    assertEquals( 1, calls.size() );
    assertFalse( "nothing saved", shared.exists() );

    failWith = new IllegalStateException( "OpenAI answered 401: Incorrect API key provided: " + key );
    t = service.testAiProviders( change( "{\"provider\":\"openai\",\"model\":\"gpt-test\",\"apiKey\":\"" + key + "\"}" ) );
    assertFalse( t.ok() );
    assertEquals( "OpenAI answered 401: Incorrect API key provided: [key]", t.error() );
    failWith = new org.pentaho.studio.common.ai.ProviderError( 429, "OpenAI: rate limit reached" );
    t = service.testAiProviders( change( "{\"provider\":\"openai\",\"model\":\"gpt-test\",\"apiKey\":\"" + key + "\"}" ) );
    assertEquals( "OpenAI: rate limit reached", t.error() );
    assertNoPieceOf( key, audit.toString() );
    assertEquals( "ai-providers test by=\"admin\" provider=openai model=\"gpt-test\" result=failed", audit.get( audit.size() - 1 ) );
    assertFalse( "nothing saved", shared.exists() );

    // A key left out is the saved one.
    shared.write( openAi( key ) );
    failWith = null;
    assertTrue( service.testAiProviders( mapper.createObjectNode() ).ok() );
  }

  @Test
  public void datasetsOwnSettingsTakeOnlyTheSwitch() {
    org.pentaho.platform.dataaccess.dataset.api.DatasetSettingsResource api = new org.pentaho.platform.dataaccess.dataset.api.DatasetSettingsResource(
      () -> service );
    jakarta.ws.rs.core.Response r = api.setAssistant( "{\"enabled\":true,\"provider\":\"CLAUDE\",\"apiKey\":\"test-claude-key-0123\"}" );
    assertEquals( 422, r.getStatus() );
    assertTrue( String.valueOf( r.getEntity() ), String.valueOf( r.getEntity() ).contains( "Administration, AI providers" ) );
    assertFalse( String.valueOf( r.getEntity() ).contains( "test-claude-key" ) );
    assertEquals( 400, api.setAssistant( "{\"enabled\":\"yes\"}" ).getStatus() );
    assertEquals( 200, api.setAssistant( "{\"enabled\":false}" ).getStatus() );
    assertFalse( settings.get().isEnabled() );
    assertEquals( 200, api.getAiProviders().getStatus() );
    admin = false;
    assertEquals( 403, api.getAiProviders().getStatus() );
    assertEquals( 403, api.setAiProviders( "{\"provider\":\"claude\"}" ).getStatus() );
    assertEquals( 403, api.testAiProviders( "" ).getStatus() );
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
    shared.write( new AiSettings( "openai-compatible", "llama3", "http://llm.internal/v1", "", "", "", "admin", 1L ) );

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
  public void aProviderNotSetUpCompletelyIsAWarningNotACall() {
    service.create( orders() );
    withModel = true;
    shared.write( new AiSettings( "azure-openai", "", "https://sales.openai.azure.com", "", "", "", "admin", 1L ) );
    DatasetService.Suggestions s = service.suggestions( "orders", null );
    assertEquals( AssistantSettings.Provider.NONE, s.getProvider() );
    assertNull( told.get() );
    assertTrue( s.getWarnings().toString(), s.getWarnings().contains(
      "The AI provider isn't set up completely (deployment, apiVersion, apiKey missing): descriptions weren't suggested" ) );
  }

  @Test
  public void theSharedProviderAnswersThroughAnOpenAiCompatibleEndpoint() throws Exception {
    HttpServer server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
    AtomicReference<String> asked = new AtomicReference<>();
    server.createContext( "/v1/chat/completions", ex -> {
      asked.set( new String( ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 ) );
      byte[] answer = ( "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":"
        + mapper.writeValueAsString( "{\"explanation\":\"Sales.\",\"columns\":[{\"name\":\"status\",\"description\":\"Order state\"}],"
        + "\"measures\":[]}" ) + "}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}" ).getBytes( StandardCharsets.UTF_8 );
      ex.sendResponseHeaders( 200, answer.length );
      ex.getResponseBody().write( answer );
      ex.close();
    } );
    server.start();
    try {
      AiSettings local = new AiSettings( "openai-compatible", "llama3", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "", "", "",
        "admin", 1L );
      DescriptionModel model = new SharedModel( Providers.open( local ) );
      DescriptionModel.Output out = model.describe( new DescriptionModel.Input( "Orders", null, List.of(), List.of(), List.of() ) );
      assertEquals( "Sales.", out.explanation() );
      assertEquals( "Order state", out.columns().get( 0 ).description() );
      JsonNode request = mapper.readTree( asked.get() );
      assertEquals( "llama3", request.get( "model" ).asText() );
      assertTrue( asked.get(), request.toString().contains( "explanation" ) );
    } finally {
      server.stop( 0 );
    }
  }

  // ------------------------------------------------------------------------------------------------
  // CWBA-811: no error or log line quotes a key. Every key here is made up.

  private static void assertNoPieceOf( String key, String text ) {
    for ( String piece : key.split( "[\\s\\p{Cntrl}\\u00a0]+" ) ) {
      // pieces as long as safeMessage takes out; shorter ones ("key:") can be ordinary words
      if ( piece.length() >= 8 ) {
        assertFalse( "quotes '" + piece + "': " + text, text.contains( piece ) );
      }
    }
  }

  @Test
  public void suggestionsNeverEchoTheKeyInWarningsOrTheLog() {
    String key = "fake-key-0123456789";
    service.create( orders() );
    shared.write( openAi( key ) );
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
  public void whatLooksLikeAKey() {
    assertTrue( Models.looksLikeKey( "sk-proj-AbC_123.xyz" ) );
    for ( String bad : new String[] { null, "", "a b", "a\nb", "a\rb", "a\tb", "a\u00a0b", "a\u2028b", "a\u0000b" } ) {
      assertFalse( String.valueOf( bad ), Models.looksLikeKey( bad ) );
    }
  }
}
