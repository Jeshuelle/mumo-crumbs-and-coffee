import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.sql.*;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

public class MumoServer {
    private static final Properties CONFIG = loadConfig();
    private static final String DB_URL = cfg("DB_URL", "db.url", "jdbc:mysql://localhost:3306/foodorder?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Manila");
    private static final String DB_USER = cfg("DB_USER", "db.user", "root");
    private static final String DB_PASS = cfg("DB_PASSWORD", "db.password", "");
    private static final String STORE_ADDRESS = "Unofficial Mumo - Crumbs and Coffee, Marikina City";
    private static final int PORT = envInt("PORT", 8080);
    /** Google sign-in client ID. Leave empty to turn the Google check off. */
    private static final String GOOGLE_CLIENT_ID = cfg("GOOGLE_CLIENT_ID", "google.client.id", "");
    private static final String BAG_ICON = "<svg class='bag-icon' viewBox='0 0 24 24' width='22' height='22' fill='none' stroke='currentColor' stroke-width='2' stroke-linecap='round' stroke-linejoin='round' aria-hidden='true'><path d='M6 2 3 6v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V6l-3-4z'/><path d='M3 6h18'/><path d='M16 10a4 4 0 0 1-8 0'/></svg>";
    private static final Map<String, long[]> LOGIN_FAILS = new ConcurrentHashMap<>();
    private static final List<String> ORDER_STATUSES = List.of("Pending", "Preparing", "Ready for Pickup", "Handed to Rider", "Delivered", "Completed", "Cancelled");

    static class UserSession {
        int id; String name, email, phone, address; boolean isAdmin;
        UserSession(int id, String name, String email, String phone, String address, boolean isAdmin) {
            this.id=id; this.name=name; this.email=email; this.phone=phone; this.address=address; this.isAdmin=isAdmin;
        }
    }
    static class BagItem {
        int productId, qty; String name, size; double price;
        BagItem(int id, String name, String size, int qty, double price) {
            this.productId=id; this.name=name; this.size=size; this.qty=qty; this.price=price;
        }
    }

    public static void main(String[] args) throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Manila"));
        ensureDatabaseSchema();
        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.setExecutor(Executors.newFixedThreadPool(12));
        server.createContext("/", MumoServer::handlePages);
        server.createContext("/api/login", MumoServer::handleLogin);
        server.createContext("/api/register", MumoServer::handleRegister);
        server.createContext("/api/logout", MumoServer::handleLogout);
        server.createContext("/api/order", MumoServer::handleCreateOrder);
        server.createContext("/api/admin/status", MumoServer::handleAdminStatus);
        server.createContext("/api/admin/delete", MumoServer::handleAdminDelete);
        server.createContext("/api/profile", MumoServer::handleProfileUpdate);
        server.createContext("/api/order-status", MumoServer::handleMyOrderStatuses);
        server.createContext("/api/admin/product/add", MumoServer::handleProductAdd);
        server.createContext("/api/admin/product/delete", MumoServer::handleProductDelete);
        server.createContext("/api/admin/product/update", MumoServer::handleProductUpdate);
        server.createContext("/public/", MumoServer::handleStatic);
        server.createContext("/images/", MumoServer::handleStatic);
        server.createContext("/img/", MumoServer::handleImage);
        server.createContext("/health", ex -> { byte[] d = "ok".getBytes(StandardCharsets.UTF_8); ex.sendResponseHeaders(200, d.length); try (OutputStream o = ex.getResponseBody()) { o.write(d); } });
        server.createContext("/api/admin/product/import", MumoServer::handleMenuImport);
        server.createContext("/style.css", MumoServer::handleStatic);
        server.createContext("/app.js", MumoServer::handleStatic);
        server.start();
        System.out.println("Mumo server running on port " + PORT + " (open http://localhost:" + PORT + " on this computer)");
    }

    /** Environment variable first (used online), then config.properties (used on your computer), then a default. */
    private static String cfg(String env, String key, String def) {
        String v = System.getenv(env);
        if (v != null && !v.isBlank()) return v.trim();
        return CONFIG.getProperty(key, def);
    }
    private static int envInt(String env, int def) {
        try { return Integer.parseInt(System.getenv(env).trim()); } catch (Exception e) { return def; }
    }

    private static Properties loadConfig() {
        Properties props = new Properties();
        Path file = Paths.get("config.properties");
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) { props.load(new InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)); }
            catch (IOException e) { System.err.println("Could not read config.properties: " + e.getMessage()); }
        } else if (System.getenv("DB_URL") == null) {
            System.err.println("WARNING: config.properties not found. Copy config.example.properties to config.properties and enter your MySQL password.");
        }
        return props;
    }

    private static Connection getConn() throws SQLException { return DriverManager.getConnection(DB_URL, DB_USER, DB_PASS); }
    private static void ensureDatabaseSchema() {
        try (Connection c=getConn(); Statement s=c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS users (id INT AUTO_INCREMENT PRIMARY KEY,name VARCHAR(120) NOT NULL,email VARCHAR(160) NOT NULL UNIQUE,phone VARCHAR(40) DEFAULT '',address TEXT,password_hash VARCHAR(255) NOT NULL,is_admin TINYINT(1) DEFAULT 0,created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            s.execute("CREATE TABLE IF NOT EXISTS products (id INT AUTO_INCREMENT PRIMARY KEY,category VARCHAR(80) NOT NULL,name VARCHAR(160) NOT NULL,description TEXT,image VARCHAR(255) DEFAULT '',prices_json TEXT NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS orders (id INT AUTO_INCREMENT PRIMARY KEY,order_code VARCHAR(40) NOT NULL UNIQUE,user_id INT NULL,customer_name VARCHAR(120) NOT NULL,customer_phone VARCHAR(40) NOT NULL,fulfillment VARCHAR(30) NOT NULL,delivery_address TEXT,payment_method VARCHAR(30) NOT NULL,payment_ref VARCHAR(120) DEFAULT '',items_json TEXT NOT NULL,subtotal DECIMAL(10,2) NOT NULL,delivery_fee DECIMAL(10,2) NOT NULL,total DECIMAL(10,2) NOT NULL,status VARCHAR(40) DEFAULT 'Pending',created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            s.execute("CREATE TABLE IF NOT EXISTS sessions (id VARCHAR(64) PRIMARY KEY,user_id INT NOT NULL,created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            s.execute("CREATE TABLE IF NOT EXISTS images (id INT AUTO_INCREMENT PRIMARY KEY,mime VARCHAR(40) NOT NULL,data MEDIUMBLOB NOT NULL,created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            s.execute("CREATE TABLE IF NOT EXISTS counters (name VARCHAR(40) PRIMARY KEY,value INT NOT NULL)");
            s.execute("INSERT IGNORE INTO counters(name,value) SELECT 'order', COALESCE(MAX(id),0) FROM orders");
            s.execute("DELETE FROM sessions WHERE created_at < (NOW() - INTERVAL 30 DAY)");
            addBestSellerColumn(c);
        } catch(Exception e) { System.err.println("Database setup failed: " + e.getMessage()); }
    }

    /** Adds the best_seller column the first time. Products named on the starter list are switched on once; after that the admin decides. */
    private static void addBestSellerColumn(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) { s.executeQuery("SELECT best_seller FROM products LIMIT 1").close(); return; }
        catch (SQLException missing) { /* column does not exist yet */ }
        try (Statement s = c.createStatement()) { s.execute("ALTER TABLE products ADD COLUMN best_seller TINYINT(1) NOT NULL DEFAULT 0"); }
        List<Integer> ids = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT id,name FROM products")) {
            while (r.next()) if (STARTER_BEST_SELLERS.contains(nameKey(r.getString("name")))) ids.add(r.getInt("id"));
        }
        for (int id : ids) try (PreparedStatement p = c.prepareStatement("UPDATE products SET best_seller=1 WHERE id=?")) { p.setInt(1, id); p.executeUpdate(); }
    }

    private static void handlePages(HttpExchange ex) throws IOException {
        String path=ex.getRequestURI().getPath(); UserSession u=getSession(ex);
        switch(path) {
            case "/": case "/index": if(u!=null&&u.isAdmin){redirect(ex,"/admin");return;} sendHtml(ex,renderHomePage(u)); break;
            case "/login": if(u!=null){redirect(ex,u.isAdmin?"/admin":"/");return;} sendHtml(ex,renderLoginPage()); break;
            case "/register": if(u!=null){redirect(ex,u.isAdmin?"/admin":"/");return;} sendHtml(ex,renderRegisterPage()); break;
            case "/orders": if(u==null){redirect(ex,"/login");return;} if(u.isAdmin){redirect(ex,"/admin");return;} sendHtml(ex,renderOrdersPage(u)); break;
            case "/profile": if(u==null){redirect(ex,"/login");return;} if(u.isAdmin){redirect(ex,"/admin");return;} sendHtml(ex,renderProfilePage(u)); break;
            case "/admin": if(u==null||!u.isAdmin){redirect(ex,"/");return;} sendHtml(ex,renderAdminPage(u)); break;
            case "/admin/products": if(u==null||!u.isAdmin){redirect(ex,"/");return;} sendHtml(ex,renderProductsAdminPage(u)); break;
            case "/admin/products/export": if(u==null||!u.isAdmin){redirect(ex,"/");return;} handleMenuExport(ex); break;
            case "/admin/products/edit": if(u==null||!u.isAdmin){redirect(ex,"/");return;} sendHtml(ex,renderProductEditPage(u,queryParam(ex,"id"))); break;
            default: sendHtml(ex,layout("Not Found",u,"<section class='panel'><h2>404 - Page Not Found</h2><a class='btn' href='/'>Back to menu</a></section>"));
        }
    }

    private static String layout(String title, UserSession u, String content) {
        StringBuilder b=new StringBuilder("<!doctype html><html lang='en'><head><meta charset='UTF-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>");
        b.append(esc(title)).append(" | MUMO</title><link rel='stylesheet' href='/public/style.css'></head><body>");
        boolean admin=u!=null&&u.isAdmin;
        b.append("<aside class='side'><a class='brand' href='").append(admin?"/admin":"/").append("'>MUMO<span>CRUMBS &amp; COFFEE</span></a><nav>");
        if(admin){
            b.append("<a href='/admin'>All Orders</a><a href='/admin/products'>Products</a>");
        } else {
            b.append("<a href='/'>Menu</a>");
            if(u!=null)b.append("<a href='/orders'>My Orders</a><a href='/profile'>Profile</a>");
            else b.append("<a href='/login'>Login</a>");
        }
        b.append("</nav></aside><main class='main'><header class='topbar'>");
        if(title.equals("Menu"))b.append("<input id='menuSearchInput' class='search' type='search' placeholder='Search menu...' oninput='filterMenuCards()' autocomplete='off'>");
        else if(admin&&title.equals("Admin"))b.append("<input id='adminSearchInput' class='search' type='search' placeholder='Search order no., customer, item, status...' oninput='filterAdminRows()' autocomplete='off'>");
        else if(admin&&title.equals("Products"))b.append("<input id='adminSearchInput' class='search' type='search' placeholder='Search product, category, price...' oninput='filterAdminRows()' autocomplete='off'>");
        else b.append("<span class='topbar-spacer'></span>");
        b.append("<div class='top-right'>");
        if(u!=null)b.append("<span class='welcome'>Hello, ").append(esc(u.name)).append("!</span>");
        if(admin){
            b.append("<button class='btn btn-small' type='button' onclick='logoutUser()'>Log out</button>");
        } else {
            if(u==null)b.append("<a class='btn btn-small header-create' href='/register'>Create Account</a>");
            b.append("<button class='bag-button' type='button' onclick='openCartDrawer()' aria-label='Open bag' title='Open bag'>").append(BAG_ICON).append("<b id='headerBagCount'>0</b></button>");
        }
        b.append("</div></header>");
        b.append("<div class='content'>").append(content).append("</div><footer><span>Mumo - Crumbs and Coffee © 2026</span></footer></main>");
        if(!admin)b.append(renderCartAndReceipt());
        String userJson="null";
        if(u!=null) userJson="{\"id\":"+u.id+",\"name\":"+json(u.name)+",\"email\":"+json(u.email)+",\"phone\":"+json(u.phone)+",\"address\":"+json(u.address)+",\"isAdmin\":"+u.isAdmin+"}";
        userJson=userJson.replace("</","<\\/");
        b.append("<script>window.MUMO_USER=").append(userJson).append(";</script><script src='/public/app.js'></script></body></html>");
        return b.toString();
    }

    private static String renderHomePage(UserSession u) {
        Map<String,List<Map<String,String>>> groups=new LinkedHashMap<>();
        try(Connection c=getConn();Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT * FROM products ORDER BY id")) {
            while(r.next()){Map<String,String> p=new HashMap<>(); p.put("id",r.getString("id"));p.put("category",r.getString("category"));p.put("name",r.getString("name"));p.put("description",r.getString("description"));p.put("image",r.getString("image"));p.put("prices_json",r.getString("prices_json"));p.put("best_seller",String.valueOf(r.getInt("best_seller")));groups.computeIfAbsent(p.get("category"),k->new ArrayList<>()).add(p);}
        } catch(Exception e){return layout("Menu",u,"<section class='panel'><h2>Unable to load menu</h2><p>Check your database connection and products table.</p><small>"+esc(e.getMessage())+"</small></section>");}
        StringBuilder h=new StringBuilder();
        h.append("<section class='hero'><div><p class='eyebrow'>CRUMBS & COFFEE</p><h1>A little comfort<br>in every cup.</h1><p>Freshly baked pastries and handcrafted drinks, made for your everyday pause.</p><a class='btn' href='#menu'>Explore the menu</a></div><div class='hero-stamp'>BAKED<br>FRESH<br>DAILY</div></section>");
        h.append("<section class='perks'><div><b>Store Pickup</b><span>Free pickup at our store</span></div><div><b>Lalamove Delivery</b><span>Fee quoted by distance</span></div><div><b>Easy Checkout</b><span>Cash or GCash transfer</span></div></section>");
        h.append("<section id='menu' class='menu-section'><div class='section-heading'><div><p class='eyebrow'>MADE WITH CARE</p><h2>Our Menu</h2></div></div>");
        if(groups.isEmpty()) h.append("<div class='empty-state'>No products found. Add products to the <b>products</b> table to display your menu.</div>");
        for(Map.Entry<String,List<Map<String,String>>> g:groups.entrySet()){
            h.append("<section class='category-block'><h3>").append(esc(g.getKey())).append("</h3><div class='product-grid'>");
            for(Map<String,String> p:g.getValue())h.append(productCardHtml(p,g.getKey()));
            h.append("</div></section>");
        }
        h.append("</section>"); return layout("Menu",u,h.toString());
    }

    /** Only used once, to switch on the first best sellers. After that the admin sets them on the Products page. */
    private static final Set<String> STARTER_BEST_SELLERS = new HashSet<>(Arrays.asList(
        "orange americano","spanish latte","mumo blend","matcha latte","basil honey citron","coco blue sky",
        "salted caramel","chips and coffee","ube cheesecake frappe","coffee jelly tiramisu","cheesy beef lasagna",
        "brigadeiro","cloud cake","chips and nuts","oatmeal revel","classic burnt","ube parmesan"));
    private static String nameKey(String n){return n==null?"":n.toLowerCase().replace("&","and").replaceAll("[^a-z0-9]+"," ").trim();}

    /** One product card. */
    private static String productCardHtml(Map<String,String> p,String category){
        Map<String,Double> prices=parsePrices(p.get("prices_json")); if(prices.isEmpty())prices.put("Regular",0.0);
        String image=normalizeImg(p.get("image")); double first=prices.values().iterator().next();
        boolean best="1".equals(p.get("best_seller"));
        StringBuilder h=new StringBuilder();
        h.append("<article class='product-card' data-cat='").append(esc(category.toLowerCase())).append("' data-name='").append(esc(p.get("name").toLowerCase())).append("' data-desc='").append(esc(nullToEmpty(p.get("description")).toLowerCase())).append("'>");
        h.append("<div class='product-media'>");
        if(best)h.append("<span class='best-banner'>Best Seller</span>");
        if(!image.isEmpty())h.append("<img class='product-image' src='").append(esc(image)).append("' alt='").append(esc(p.get("name"))).append("' onerror=\"this.style.display='none'\">");
        else h.append("<div class='product-placeholder'>MUMO</div>");
        h.append("</div>");
        h.append("<div class='product-info'><p class='eyebrow'>").append(esc(category)).append("</p><h4>").append(esc(p.get("name"))).append("</h4><p class='description'>").append(esc(p.get("description"))).append("</p><div class='product-bottom'>");
        String id=p.get("id");
        if(prices.size()>1){h.append("<select id='size-").append(id).append("' class='size-select' onchange='updateCardPrice(").append(id).append(")'>");for(Map.Entry<String,Double> pr:prices.entrySet())h.append("<option value='").append(esc(pr.getKey())).append("' data-price='").append(pr.getValue()).append("'>").append(esc(pr.getKey())).append(" · ₱").append(money(pr.getValue())).append("</option>");h.append("</select>");}
        else {String size=prices.keySet().iterator().next();h.append("<input type='hidden' id='size-").append(id).append("' value='").append(esc(size)).append("' data-price='").append(first).append("'>");}
        h.append("<strong id='price-").append(id).append("'>₱").append(money(first)).append("</strong></div><button class='add-button' type='button' onclick=\"addCardToBag(").append(id).append(", ").append(esc(js(p.get("name")))).append(", ").append(esc(js(image))).append(")\">Add to bag +</button></div></article>");
        return h.toString();
    }

    private static String renderLoginPage(){return layout("Login",null,"<section class='auth-wrap'><form class='panel auth-panel' onsubmit='submitLogin(event)'><p class='eyebrow'>WELCOME BACK</p><h1>Sign in</h1><div id='authAlert' class='alert hidden'></div><label>Email<input id='loginEmail' type='email' required></label><label>Password<input id='loginPassword' type='password' required></label><button class='btn full' type='submit'>Login</button><p class='form-foot'>New to Mumo? <a href='/register'>Create an account</a></p></form></section>");}
    private static String renderRegisterPage(){
        String google=GOOGLE_CLIENT_ID.isEmpty()?"":"<div id='googleBox' class='google-box' data-client-id='"+esc(GOOGLE_CLIENT_ID)+"'><b>Step 1: Verify your Google account</b><p class='muted'>We use Google to confirm that your email really exists.</p><div id='googleButton'></div><p id='googleStatus' class='google-status'></p></div>";
        String emailLabel=GOOGLE_CLIENT_ID.isEmpty()?"Email":"Email (filled in by Google)";
        return layout("Register",null,"<section class='auth-wrap'><form class='panel auth-panel' autocomplete='off' onsubmit='submitRegister(event)'><p class='eyebrow'>JOIN THE MUMO COMMUNITY</p><h1>Create account</h1><div id='authAlert' class='alert hidden'></div>"+google+"<label>Full name<input id='regName' required maxlength='120'></label><label>"+emailLabel+"<input id='regEmail' name='mumo-new-email' type='email' autocomplete='off' readonly onfocus=\"this.removeAttribute('readonly')\" required></label><label>Mobile number"+phoneField("regPhone","")+"</label><label>Default delivery address<textarea id='regAddress' rows='2'></textarea></label><label>Password (at least 6 characters)<input id='regPassword' name='mumo-new-password' type='password' minlength='6' autocomplete='new-password' readonly onfocus=\"this.removeAttribute('readonly')\" required></label><button class='btn full' type='submit'>Create account</button><p class='form-foot'>Already registered? <a href='/login'>Sign in</a></p></form></section>");
    }

    /** Asks Google whether this sign-in token is real. Returns the verified email and name, or null. */
    private static String[] verifyGoogleToken(String token){
        if(token==null||!token.matches("[A-Za-z0-9._-]{20,4096}"))return null;
        try{
            HttpClient client=HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(8)).build();
            HttpRequest req=HttpRequest.newBuilder(URI.create("https://oauth2.googleapis.com/tokeninfo?id_token="+URLEncoder.encode(token,StandardCharsets.UTF_8))).timeout(java.time.Duration.ofSeconds(10)).GET().build();
            HttpResponse<String> res=client.send(req,HttpResponse.BodyHandlers.ofString());
            if(res.statusCode()!=200)return null;
            return checkGoogleClaims(res.body());
        }catch(Exception e){System.err.println("Google verification failed: "+e.getMessage());return null;}
    }
    /** Checks the answer from Google: right app, Google-issued, email confirmed by Google. */
    static String[] checkGoogleClaims(String body){
        String aud=jsonField(body,"aud"),iss=jsonField(body,"iss"),email=jsonField(body,"email").toLowerCase(),verified=jsonField(body,"email_verified"),name=jsonField(body,"name");
        long exp=0;try{exp=Long.parseLong(jsonField(body,"exp"));}catch(Exception ignored){}
        boolean ok=aud.equals(GOOGLE_CLIENT_ID)&&(iss.equals("accounts.google.com")||iss.equals("https://accounts.google.com"))&&verified.equals("true")&&!email.isEmpty()&&exp>System.currentTimeMillis()/1000;
        return ok?new String[]{email,name}:null;
    }

    private static String renderOrdersPage(UserSession u){StringBuilder active=new StringBuilder(),history=new StringBuilder();try(Connection c=getConn();PreparedStatement p=c.prepareStatement("SELECT * FROM orders WHERE user_id=? ORDER BY created_at DESC")){p.setInt(1,u.id);try(ResultSet r=p.executeQuery()){while(r.next()){String status=r.getString("status");String card=orderCard(r);if(Set.of("Delivered","Completed","Cancelled").contains(status))history.append(card);else active.append(card);}}}catch(Exception e){return layout("My Orders",u,"<div class='panel'>Could not load orders: "+esc(e.getMessage())+"</div>");}return layout("My Orders",u,"<p class='eyebrow'>YOUR PURCHASES</p><h1>My Orders</h1><h2>Current orders</h2>"+(active.length()==0?"<p class='empty-state'>No active orders right now.</p>":active)+"<h2>Order history</h2>"+(history.length()==0?"<p class='empty-state'>No past orders yet.</p>":history));}
    private static String orderCard(ResultSet r)throws SQLException{String payload=receiptPayload(r);return "<article class='order-card' data-oid='"+r.getInt("id")+"'><div><b>"+esc(r.getString("order_code"))+"</b><span class='status'>"+esc(r.getString("status"))+"</span></div><p>"+esc(r.getString("created_at"))+" · "+esc(r.getString("fulfillment"))+"</p><strong>Total: ₱"+money(r.getDouble("total"))+"</strong><button class='btn btn-small' data-order='"+esc(payload)+"' onclick='openReceiptFromData(this)'>View receipt</button></article>";}
    private static String renderAdminPage(UserSession u){
        StringBuilder rows=new StringBuilder();
        int count=0,pending=0;
        SimpleDateFormat fmt=new SimpleDateFormat("MMM dd, yyyy hh:mm a");
        try(Connection c=getConn();Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT * FROM orders ORDER BY id DESC")){
            while(r.next()){
                count++;
                int id=r.getInt("id");
                String status=r.getString("status");
                if("Pending".equals(status))pending++;
                boolean delivery="Delivery".equals(r.getString("fulfillment"));
                StringBuilder items=new StringBuilder("<ul class='item-list'>");
                int qty=0;
                for(BagItem it:parseBagItems(nullToEmpty(r.getString("items_json")))){
                    qty+=it.qty;
                    items.append("<li>").append(esc(it.name));
                    if(!it.size.equalsIgnoreCase("Regular"))items.append(" <small>(").append(esc(it.size)).append(")</small>");
                    items.append(" <b>&times; ").append(it.qty).append("</b></li>");
                }
                items.append("</ul>");
                Timestamp ts=r.getTimestamp("created_at");
                rows.append("<tr><td><b>").append(esc(r.getString("order_code"))).append("</b></td>")
                    .append("<td>").append(ts==null?"":esc(fmt.format(ts))).append("</td>")
                    .append("<td>").append(esc(r.getString("customer_name"))).append("</td>")
                    .append("<td>").append(esc(r.getString("customer_phone"))).append("</td>")
                    .append("<td><span class='tag'>").append(esc(r.getString("fulfillment"))).append("</span><br>").append(delivery?esc(r.getString("delivery_address")):"Store pickup").append("</td>")
                    .append("<td>").append(items).append("</td>")
                    .append("<td class='num'>").append(qty).append("</td>")
                    .append("<td class='num'>₱").append(money(r.getDouble("total"))).append("</td>")
                    .append("<td><span class='status'>").append(esc(status)).append("</span><div class='admin-actions'><select id='status-sel-").append(id).append("'>");
                for(String st:ORDER_STATUSES)rows.append("<option").append(st.equals(status)?" selected":"").append(">").append(esc(st)).append("</option>");
                rows.append("</select><button class='btn btn-small' onclick='updateOrderStatus(").append(id).append(")'>Save</button></div></td>")
                    .append("<td><div class='admin-actions'><button class='btn btn-small btn-light' data-order='").append(esc(receiptPayload(r))).append("' onclick='openReceiptFromData(this)'>Receipt</button><button class='btn btn-small btn-danger' onclick='deleteOrder(").append(id).append(")'>Delete</button></div></td></tr>");
            }
        }catch(Exception e){return layout("Admin",u,"<div class='panel'>Could not load orders: "+esc(e.getMessage())+"</div>");}
        String table=rows.length()==0?"<p class='empty-state'>No orders yet.</p>":"<div class='table-wrap'><table class='admin-table'><thead><tr><th>Order No.</th><th>Date &amp; time</th><th>Customer</th><th>Contact</th><th>Fulfillment / address</th><th>Items</th><th>Qty</th><th>Total</th><th>Status</th><th>Actions</th></tr></thead><tbody>"+rows+"</tbody></table></div>";
        return layout("Admin",u,"<p class='eyebrow'>STORE MANAGEMENT</p><h1>All orders</h1><p class='muted'>"+count+" order(s) · "+pending+" pending</p>"+table);
    }

    private static String optionRowHtml(String label){return optionRowHtml(label,"");}
    private static String optionRowHtml(String label,String price){
        return "<div class='option-row'><input class='opt-label' placeholder='Option (e.g. Regular, Hot 12oz)' maxlength='40' value='"+esc(label)+"'><input class='opt-price' type='number' min='0.01' step='0.01' placeholder='Price' value='"+esc(price)+"'><button type='button' class='btn btn-small btn-light' onclick='removeOptionRow(this)' aria-label='Remove option'>&times;</button></div>";
    }

    private static String renderProductsAdminPage(UserSession u){
        StringBuilder rows=new StringBuilder(),cats=new StringBuilder();
        Set<String> seen=new LinkedHashSet<>();
        int count=0;
        try(Connection c=getConn();Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT * FROM products ORDER BY category, id")){
            while(r.next()){
                count++;
                String cat=r.getString("category");
                seen.add(cat);
                String image=normalizeImg(r.getString("image"));
                StringBuilder opts=new StringBuilder();
                for(Map.Entry<String,Double> e:parsePrices(r.getString("prices_json")).entrySet())opts.append("<span class='opt-chip'>").append(esc(e.getKey())).append(" · ₱").append(money(e.getValue())).append("</span>");
                rows.append("<tr><td>").append(image.isEmpty()?"<div class='thumb thumb-empty'>MUMO</div>":"<img class='thumb' src='"+esc(image)+"' alt=''>")
                    .append("</td><td><b>").append(esc(r.getString("name"))).append("</b>").append(r.getInt("best_seller")==1?" <span class='best-chip'>Best seller</span>":"").append("<br><small class='muted'>").append(esc(nullToEmpty(r.getString("description")))).append("</small></td><td>")
                    .append(esc(cat)).append("</td><td>").append(opts).append("</td><td><div class='admin-actions'><button class='btn btn-small btn-light' type='button' onclick=\"window.location.href='/admin/products/edit?id=").append(r.getInt("id")).append("'\">Edit</button><button class='btn btn-small btn-danger' onclick='deleteProduct(")
                    .append(r.getInt("id")).append(", ").append(esc(js(r.getString("name")))).append(")'>Delete</button></div></td></tr>");
            }
        }catch(Exception e){return layout("Products",u,"<div class='panel'>Could not load products: "+esc(e.getMessage())+"</div>");}
        for(String cat:seen)cats.append("<option value='").append(esc(cat)).append("'>");
        String form="<section class='panel'><h2 class='panel-title'>Add a product</h2><div id='productAlert' class='alert hidden'></div><form onsubmit='submitAddProduct(event)'>"
            +"<div class='form-grid'><label>Category<input id='prodCategory' list='categoryList' required maxlength='80' placeholder='e.g. Coffee, Brownies'></label>"
            +"<label>Product name<input id='prodName' required maxlength='160'></label></div><datalist id='categoryList'>"+cats+"</datalist>"
            +"<label>Description (optional)<textarea id='prodDesc' rows='2' maxlength='300'></textarea></label>"
            +"<label>Photo (optional, resized automatically)<input id='prodImage' type='file' accept='image/png,image/jpeg,image/webp,image/gif'></label>"
            +"<label class='check-row'><input type='checkbox' id='prodBest'> Best seller (shows a black banner on the photo)</label>"
            +"<p class='field-title'>Options &amp; prices</p><div id='optionRows'>"+optionRowHtml("Regular")+"</div>"
            +"<button type='button' class='btn btn-small btn-light' onclick='addOptionRow()'>+ Add option</button>"
            +"<p class='muted small'>Use more than one option for sizes or temperatures, for example Hot 12oz and Iced 16oz.</p>"
            +"<button class='btn' type='submit'>Add product</button></form></section>";
        String menuTools="<section class='panel'><h2 class='panel-title'>Move the menu to another copy of the system</h2><p class='muted small'>Download this menu as a file, then load it on another copy (for example the online version). Products that already exist are skipped. Photos uploaded through this page stay with their own copy and must be uploaded again.</p><div class='admin-actions'><a class='btn btn-light' href='/admin/products/export'>Download menu file</a></div><p class='field-title'>Load a menu file</p><input id='menuFile' type='file' accept='.txt,text/plain'> <button class='btn btn-small' type='button' onclick='importMenu()'>Load menu</button></section>";
        String list=count==0?"<p class='empty-state'>No products yet. Add your first product above.</p>":"<div class='table-wrap'><table class='admin-table'><thead><tr><th>Photo</th><th>Product</th><th>Category</th><th>Options &amp; prices</th><th></th></tr></thead><tbody>"+rows+"</tbody></table></div>";
        return layout("Products",u,"<p class='eyebrow'>STORE MANAGEMENT</p><h1>Products</h1>"+form+"<h2>Current menu ("+count+")</h2>"+list+menuTools);
    }
    private static String renderProfilePage(UserSession u){return layout("Profile",u,"<section class='auth-wrap'><form class='panel auth-panel' onsubmit='submitProfileUpdate(event)'><p class='eyebrow'>ACCOUNT SETTINGS</p><h1>My profile</h1><div id='profileAlert' class='alert hidden'></div><label>Full name<input id='profName' value='"+esc(u.name)+"' required></label><label>Email<input value='"+esc(u.email)+"' disabled></label><label>Mobile number"+phoneField("profPhone",u.phone)+"</label><label>Delivery address<textarea id='profAddress'>"+esc(u.address)+"</textarea></label><label>New password (optional)<input id='profNewPass' type='password' minlength='6'></label><button class='btn full'>Update profile</button><div class='logout-box'><button type='button' class='btn btn-light full' onclick='logoutUser()'>Log out</button></div></form></section>");}

    private static String renderCartAndReceipt(){return "<div id='cartBackdrop' class='drawer-backdrop hidden' onclick='closeCartDrawer()'></div><aside id='cartDrawer' class='drawer'><div class='drawer-head'><h2>Your bag</h2><button class='close-button' onclick='closeCartDrawer()'>×</button></div><div id='cartItemsList' class='drawer-body'></div><div class='drawer-foot'><label>Fulfillment<select id='chkFulfillment' onchange='toggleDeliveryFields()'><option value='Pickup'>Store pickup · Free</option><option value='Delivery'>Lalamove delivery · fee quoted by distance</option></select></label><div id='pickupInfoBox' class='checkout-note'>Pickup at: "+esc(STORE_ADDRESS)+"</div><div id='deliveryAddressBox' class='hidden'><label>Delivery address<textarea id='chkAddress' rows='2'></textarea></label><div class='checkout-note'>Note: Lalamove's delivery charge is not included. It will be quoted based on your location and distance, and paid separately to the rider.</div></div><label>Customer name<input id='chkName' required></label><label>Contact number"+phoneField("chkPhone","")+"</label><label>Payment method<select id='chkPayment'><option value='Cash'>Cash (pickup only)</option><option value='GCash'>Online payment (GCash)</option></select></label><div id='onlinePayNote' class='checkout-note hidden'>Cash is not available for delivery. Online payment details will be sent to you once your order is confirmed.</div><div class='totals'><div><span>Subtotal</span><b id='bagSubtotal'>₱0.00</b></div><div><span>Delivery fee</span><b id='bagDeliveryFee'>₱0.00</b></div><div class='grand'><span>Total</span><b id='bagGrandTotal'>₱0.00</b></div></div><button class='btn full' onclick='placeOrder()'>Place order</button></div></aside><div id='receiptModal' class='modal-wrap hidden'><div class='modal-card'><div class='drawer-head'><h2>Order receipt</h2><button class='close-button' onclick='closeReceiptModal()'>×</button></div><div id='receiptBody' class='receipt-body'></div><button class='btn full' onclick='closeReceiptModal()'>Done</button></div></div>";}

    // API handlers
    private static void handleLogin(HttpExchange ex)throws IOException{if(!post(ex))return;Map<String,String>b=parseForm(readBody(ex));String emailKey=b.getOrDefault("email","").trim().toLowerCase();if(loginBlocked(emailKey)){sendJson(ex,429,errorJson("Too many failed attempts. Please wait 10 minutes and try again."));return;}try(Connection c=getConn();PreparedStatement p=c.prepareStatement("SELECT * FROM users WHERE email=?")){p.setString(1,b.getOrDefault("email","").trim().toLowerCase());try(ResultSet r=p.executeQuery()){if(r.next()&&verifyPassword(b.getOrDefault("password",""),r.getString("password_hash"))){UserSession u=new UserSession(r.getInt("id"),r.getString("name"),r.getString("email"),r.getString("phone"),r.getString("address"),r.getInt("is_admin")==1);LOGIN_FAILS.remove(emailKey);setSession(ex,u);sendJson(ex,200,"{\"ok\":true}");return;}}loginFailed(emailKey);sendJson(ex,401,errorJson("Invalid email or password."));}catch(Exception e){sendJson(ex,500,errorJson("Login failed. Check the database connection."));}}
    private static void handleRegister(HttpExchange ex)throws IOException{if(!post(ex))return;Map<String,String>b=parseForm(readBody(ex));String name=b.getOrDefault("name","").trim(),email=b.getOrDefault("email","").trim().toLowerCase(),phone=b.getOrDefault("phone","").trim(),address=b.getOrDefault("address","").trim(),pass=b.getOrDefault("password","");if(!GOOGLE_CLIENT_ID.isEmpty()){String[] g=verifyGoogleToken(b.getOrDefault("google_credential",""));if(g==null){sendJson(ex,400,errorJson("Google verification failed or expired. Please click the Google button again."));return;}email=g[0];}if(!phone.matches("\\+639\\d{9}")){sendJson(ex,400,errorJson("Mobile number must be +63 followed by 10 digits starting with 9 (for example +639171234567)."));return;}if(name.isEmpty()||email.isEmpty()||pass.length()<6){sendJson(ex,400,errorJson("Complete the required fields. Password must be at least 6 characters."));return;}try(Connection c=getConn();PreparedStatement p=c.prepareStatement("INSERT INTO users(name,email,phone,address,password_hash,is_admin) VALUES(?,?,?,?,?,0)",Statement.RETURN_GENERATED_KEYS)){p.setString(1,name);p.setString(2,email);p.setString(3,phone);p.setString(4,address);p.setString(5,hashPassword(pass));p.executeUpdate();try(ResultSet r=p.getGeneratedKeys()){int id=r.next()?r.getInt(1):0;setSession(ex,new UserSession(id,name,email,phone,address,false));}sendJson(ex,200,"{\"ok\":true}");}catch(SQLIntegrityConstraintViolationException e){sendJson(ex,409,errorJson("That email address is already registered."));}catch(Exception e){sendJson(ex,500,errorJson("Registration failed. Check the database connection."));}}
    private static void handleLogout(HttpExchange ex)throws IOException{String sid=getCookie(ex,"MUMO_SID");if(sid!=null&&sid.length()<=64){try(Connection c=getConn();PreparedStatement p=c.prepareStatement("DELETE FROM sessions WHERE id=?")){p.setString(1,sid);p.executeUpdate();}catch(SQLException ignored){}}ex.getResponseHeaders().add("Set-Cookie","MUMO_SID=; Path=/; Max-Age=0; HttpOnly");sendJson(ex,200,"{\"ok\":true}");}

    private static void handleCreateOrder(HttpExchange ex)throws IOException{if(!post(ex))return;Map<String,String>b=parseForm(readBody(ex));UserSession u=getSession(ex);if(u==null){sendJson(ex,401,errorJson("Please create an account or log in to place an order."));return;}if(u.isAdmin){sendJson(ex,403,errorJson("Admin accounts cannot place orders."));return;}String customer=b.getOrDefault("customer","").trim(),phone=b.getOrDefault("phone","").trim(),fulfillment=b.getOrDefault("fulfillment","Pickup"),address=b.getOrDefault("address","").trim(),payment=b.getOrDefault("payment","Cash"),ref="";if(!payment.equals("Cash")&&!payment.equals("GCash")){sendJson(ex,400,errorJson("Choose a valid payment method."));return;}if(fulfillment.equals("Delivery")&&payment.equals("Cash")){sendJson(ex,400,errorJson("Cash payment is only available for pickup. Please choose online payment for delivery."));return;}if(!phone.matches("\\+639\\d{9}")){sendJson(ex,400,errorJson("Mobile number must be +63 followed by 10 digits starting with 9 (for example +639171234567)."));return;}if(customer.isEmpty()||phone.isEmpty()){sendJson(ex,400,errorJson("Name and phone number are required."));return;}if(!fulfillment.equals("Pickup")&&!fulfillment.equals("Delivery")){sendJson(ex,400,errorJson("Choose a valid fulfillment method."));return;}if(fulfillment.equals("Delivery")&&address.isEmpty()){sendJson(ex,400,errorJson("Delivery address is required."));return;}if(!payment.equals("Cash")&&!payment.equals("GCash")){sendJson(ex,400,errorJson("Choose a valid payment method."));return;}
        List<BagItem> items=parseBagItems(b.getOrDefault("items","[]"));if(items.isEmpty()){sendJson(ex,400,errorJson("Your bag is empty or contains invalid items."));return;}double subtotal=0;StringBuilder itemJson=new StringBuilder("[");try(Connection c=getConn()){for(int i=0;i<items.size();i++){BagItem item=items.get(i);try(PreparedStatement p=c.prepareStatement("SELECT name,prices_json FROM products WHERE id=?")){p.setInt(1,item.productId);try(ResultSet r=p.executeQuery()){if(!r.next()){sendJson(ex,400,errorJson("A product in your bag is no longer available."));return;}Map<String,Double> prices=parsePrices(r.getString("prices_json"));Double actual=prices.get(item.size);if(actual==null){sendJson(ex,400,errorJson("A selected product option is no longer available."));return;}item.name=r.getString("name");item.price=actual;item.qty=Math.max(1,Math.min(item.qty,50));subtotal+=item.price*item.qty;}}if(i>0)itemJson.append(',');itemJson.append("{\"productId\":").append(item.productId).append(",\"name\":").append(json(item.name)).append(",\"size\":").append(json(item.size)).append(",\"price\":").append(item.price).append(",\"qty\":").append(item.qty).append('}');}itemJson.append(']');double fee=0,total=subtotal;String code="";String savedAddress=fulfillment.equals("Delivery")?address:STORE_ADDRESS;c.setAutoCommit(false);try{code=nextOrderCode(c);try(PreparedStatement p=c.prepareStatement("INSERT INTO orders(order_code,user_id,customer_name,customer_phone,fulfillment,delivery_address,payment_method,payment_ref,items_json,subtotal,delivery_fee,total,status) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,'Pending')")){p.setString(1,code);if(u==null)p.setNull(2,Types.INTEGER);else p.setInt(2,u.id);p.setString(3,customer);p.setString(4,phone);p.setString(5,fulfillment);p.setString(6,savedAddress);p.setString(7,payment);p.setString(8,ref);p.setString(9,itemJson.toString());p.setDouble(10,subtotal);p.setDouble(11,fee);p.setDouble(12,total);p.executeUpdate();}c.commit();}catch(SQLException|RuntimeException e2){c.rollback();throw e2;}finally{c.setAutoCommit(true);}String receipt="{\"code\":"+json(code)+",\"date\":\"Just now\",\"customer\":"+json(customer)+",\"phone\":"+json(phone)+",\"fulfillment\":"+json(fulfillment)+",\"address\":"+json(savedAddress)+",\"payment\":"+json(payment)+",\"ref\":"+json(ref)+",\"subtotal\":"+subtotal+",\"deliveryFee\":"+fee+",\"total\":"+total+",\"status\":\"Pending\",\"items\":"+itemJson+"}";sendJson(ex,200,"{\"ok\":true,\"order\":"+receipt+"}");}catch(Exception e){sendJson(ex,500,errorJson("Could not place order. Check your database connection."));}}

    private static void handleAdminStatus(HttpExchange ex)throws IOException{if(!post(ex))return;UserSession u=getSession(ex);if(u==null||!u.isAdmin){sendJson(ex,403,errorJson("Administrator access required."));return;}Map<String,String>b=parseForm(readBody(ex));String status=b.getOrDefault("status","");int id=parseInt(b.get("id"));if(!ORDER_STATUSES.contains(status)){sendJson(ex,400,errorJson("Invalid order status."));return;}try(Connection c=getConn();PreparedStatement p=c.prepareStatement("UPDATE orders SET status=? WHERE id=?")){p.setString(1,status);p.setInt(2,id);p.executeUpdate();sendJson(ex,200,"{\"ok\":true}");}catch(Exception e){sendJson(ex,500,errorJson("Could not update order status."));}}
    private static void handleAdminDelete(HttpExchange ex)throws IOException{if(!post(ex))return;UserSession u=getSession(ex);if(u==null||!u.isAdmin){sendJson(ex,403,errorJson("Administrator access required."));return;}Map<String,String>b=parseForm(readBody(ex));try(Connection c=getConn();PreparedStatement p=c.prepareStatement("DELETE FROM orders WHERE id=?")){p.setInt(1,parseInt(b.get("id")));p.executeUpdate();sendJson(ex,200,"{\"ok\":true}");}catch(Exception e){sendJson(ex,500,errorJson("Could not delete order."));}}
    private static void handleProfileUpdate(HttpExchange ex)throws IOException{if(!post(ex))return;UserSession u=getSession(ex);if(u==null){sendJson(ex,401,errorJson("Please sign in again."));return;}Map<String,String>b=parseForm(readBody(ex));String name=b.getOrDefault("name","").trim(),phone=b.getOrDefault("phone","").trim(),address=b.getOrDefault("address","").trim(),pass=b.getOrDefault("newPassword","");if(!phone.matches("\\+639\\d{9}")){sendJson(ex,400,errorJson("Mobile number must be +63 followed by 10 digits starting with 9 (for example +639171234567)."));return;}if(name.isEmpty()||(!pass.isEmpty()&&pass.length()<6)){sendJson(ex,400,errorJson("Enter a name. A new password must be at least 6 characters."));return;}try(Connection c=getConn()){String sql=pass.isEmpty()?"UPDATE users SET name=?,phone=?,address=? WHERE id=?":"UPDATE users SET name=?,phone=?,address=?,password_hash=? WHERE id=?";try(PreparedStatement p=c.prepareStatement(sql)){p.setString(1,name);p.setString(2,phone);p.setString(3,address);if(pass.isEmpty())p.setInt(4,u.id);else{p.setString(4,hashPassword(pass));p.setInt(5,u.id);}p.executeUpdate();}u.name=name;u.phone=phone;u.address=address;sendJson(ex,200,"{\"ok\":true}");}catch(Exception e){sendJson(ex,500,errorJson("Could not update profile."));}}

    private static String orderNo(int id){return String.format("MUMO-%05d",id);}
    private static String nextOrderCode(Connection c)throws SQLException{
        int n=0;boolean found=false;
        try(PreparedStatement p=c.prepareStatement("SELECT value FROM counters WHERE name='order' FOR UPDATE");ResultSet r=p.executeQuery()){if(r.next()){n=r.getInt(1);found=true;}}
        if(!found){try(PreparedStatement p=c.prepareStatement("INSERT INTO counters(name,value) VALUES('order',0)")){p.executeUpdate();}}
        try(PreparedStatement p=c.prepareStatement("UPDATE counters SET value=? WHERE name='order'")){p.setInt(1,n+1);p.executeUpdate();}
        return orderNo(n+1);
    }

    /** Reads the option list sent by the Add Product form: [{"label":"Hot 12oz","price":"110.00"}, ...] */
    private static Map<String,Double> parseOptions(String raw){
        Map<String,Double> opts=new LinkedHashMap<>();
        Matcher m=Pattern.compile("\\{([^{}]*)}").matcher(raw==null?"":raw);
        while(m.find()){
            String label=jsonField(m.group(1),"label").replaceAll("[\"\\\\{}]","").trim();
            String priceText=jsonField(m.group(1),"price").trim();
            if(label.isEmpty()&&priceText.isEmpty())continue;
            double price;
            try{price=Double.parseDouble(priceText);}catch(NumberFormatException e){throw new IllegalArgumentException("Every option needs a valid price.");}
            if(label.isEmpty()||label.length()>40||!(price>0&&price<=100000))throw new IllegalArgumentException("Each option needs a label (up to 40 characters) and a price above 0.");
            if(opts.containsKey(label))throw new IllegalArgumentException("Option labels must be different from each other.");
            opts.put(label,Math.round(price*100)/100.0);
        }
        if(opts.isEmpty())throw new IllegalArgumentException("Add at least one option with a price.");
        return opts;
    }

    private static String buildPricesJson(Map<String,Double> opts){
        StringBuilder sb=new StringBuilder("{");
        int i=0;
        for(Map.Entry<String,Double> e:opts.entrySet()){
            if(i++>0)sb.append(',');
            sb.append('"').append(e.getKey()).append("\":").append(String.format(Locale.ROOT,"%.2f",e.getValue()));
        }
        return sb.append('}').toString();
    }

    private static String queryParam(HttpExchange ex,String key){
        String q=ex.getRequestURI().getRawQuery();
        if(q==null)return "";
        for(String part:q.split("&")){String[] kv=part.split("=",2);if(kv.length==2&&kv[0].equals(key))return URLDecoder.decode(kv[1],StandardCharsets.UTF_8);}
        return "";
    }

    /** Saves an uploaded product photo in the database and returns its web path (/img/ID), or "" if no photo was sent. */
    private static String saveProductImage(Map<String,String> b){
        String imageData=b.getOrDefault("imageData","");
        if(imageData.isEmpty())return "";
        String fileName=b.getOrDefault("imageName","");
        String ext=fileName.lastIndexOf('.')>=0?fileName.substring(fileName.lastIndexOf('.')+1).toLowerCase(Locale.ROOT):"";
        if(!Set.of("png","jpg","jpeg","webp","gif").contains(ext))throw new IllegalArgumentException("Photo must be a PNG, JPG, WEBP or GIF image.");
        byte[] bytes;
        try{bytes=Base64.getDecoder().decode(imageData);}catch(IllegalArgumentException e){throw new IllegalArgumentException("Could not read the photo. Try a different image.");}
        if(bytes.length>2*1024*1024)throw new IllegalArgumentException("Photo must be 2 MB or smaller.");
        String mime=ext.equals("png")?"image/png":ext.equals("webp")?"image/webp":ext.equals("gif")?"image/gif":"image/jpeg";
        try(Connection c=getConn();PreparedStatement p=c.prepareStatement("INSERT INTO images(mime,data) VALUES(?,?)",Statement.RETURN_GENERATED_KEYS)){
            p.setString(1,mime);p.setBytes(2,bytes);p.executeUpdate();
            try(ResultSet r=p.getGeneratedKeys()){if(r.next())return "/img/"+r.getInt(1);}
        }catch(SQLException e){System.err.println("Could not save photo: "+e.getMessage());}
        throw new IllegalArgumentException("Could not save the photo. Try again.");
    }

    /** Removes an old photo row. Photos that are part of the project files (/images/...) are never touched. */
    private static void deleteOldProductImage(String path){
        if(path==null||!path.startsWith("/img/"))return;
        try(Connection c=getConn();PreparedStatement p=c.prepareStatement("DELETE FROM images WHERE id=?")){p.setInt(1,Integer.parseInt(path.substring(5)));p.executeUpdate();}
        catch(Exception ignored){}
    }

    private static void handleImage(HttpExchange ex)throws IOException{
        int id;
        try{id=Integer.parseInt(ex.getRequestURI().getPath().substring("/img/".length()));}catch(Exception e){ex.sendResponseHeaders(404,-1);return;}
        try(Connection c=getConn();PreparedStatement p=c.prepareStatement("SELECT mime,data FROM images WHERE id=?")){
            p.setInt(1,id);
            try(ResultSet r=p.executeQuery()){
                if(!r.next()){ex.sendResponseHeaders(404,-1);return;}
                byte[] data=r.getBytes("data");
                ex.getResponseHeaders().set("Content-Type",r.getString("mime"));
                ex.getResponseHeaders().set("X-Content-Type-Options","nosniff");
                ex.getResponseHeaders().set("Cache-Control","public, max-age=31536000, immutable");
                ex.sendResponseHeaders(200,data.length);
                try(OutputStream o=ex.getResponseBody()){o.write(data);}
            }
        }catch(SQLException e){ex.sendResponseHeaders(500,-1);}
    }

    private static String renderProductEditPage(UserSession u,String idText){
        int id;
        try{id=Integer.parseInt(idText.trim());}catch(NumberFormatException e){return layout("Products",u,"<div class='panel'><p>That product could not be found.</p><a class='btn' href='/admin/products'>Back to products</a></div>");}
        StringBuilder cats=new StringBuilder();
        String category="",name="",desc="",image="",prices="";
        boolean found=false,best=false;
        try(Connection c=getConn()){
            try(PreparedStatement p=c.prepareStatement("SELECT * FROM products WHERE id=?")){
                p.setInt(1,id);
                try(ResultSet r=p.executeQuery()){
                    if(r.next()){found=true;category=r.getString("category");name=r.getString("name");desc=nullToEmpty(r.getString("description"));image=nullToEmpty(r.getString("image"));prices=nullToEmpty(r.getString("prices_json"));best=r.getInt("best_seller")==1;}
                }
            }
            if(found)try(Statement st=c.createStatement();ResultSet r=st.executeQuery("SELECT DISTINCT category FROM products ORDER BY category")){
                while(r.next())cats.append("<option value='").append(esc(r.getString(1))).append("'>");
            }
        }catch(Exception e){return layout("Products",u,"<div class='panel'>Could not load the product: "+esc(e.getMessage())+"</div>");}
        if(!found)return layout("Products",u,"<div class='panel'><p>That product could not be found. It may have been deleted.</p><a class='btn' href='/admin/products'>Back to products</a></div>");
        StringBuilder rows=new StringBuilder();
        for(Map.Entry<String,Double> e:parsePrices(prices).entrySet())rows.append(optionRowHtml(e.getKey(),String.format(Locale.ROOT,"%.2f",e.getValue())));
        if(rows.length()==0)rows.append(optionRowHtml("Regular"));
        String shown=normalizeImg(image);
        String photo=shown.isEmpty()?"<p class='muted small'>No photo yet.</p>":"<div class='edit-photo'><img class='thumb' src='"+esc(shown)+"' alt=''><label class='check-row'><input type='checkbox' id='prodRemoveImage'> Remove current photo</label></div>";
        String form="<section class='panel'><h2 class='panel-title'>Edit product</h2><div id='productAlert' class='alert hidden'></div><form onsubmit='submitEditProduct(event)'>"
            +"<input type='hidden' id='prodId' value='"+id+"'>"
            +"<div class='form-grid'><label>Category<input id='prodCategory' list='categoryList' required maxlength='80' value='"+esc(category)+"'></label>"
            +"<label>Product name<input id='prodName' required maxlength='160' value='"+esc(name)+"'></label></div><datalist id='categoryList'>"+cats+"</datalist>"
            +"<label>Description (optional)<textarea id='prodDesc' rows='2' maxlength='300'>"+esc(desc)+"</textarea></label>"
            +"<label class='check-row'><input type='checkbox' id='prodBest'"+(best?" checked":"")+"> Best seller (shows a black banner on the photo)</label>"
            +"<p class='field-title'>Photo</p>"+photo
            +"<label>Upload a new photo (optional, resized automatically)<input id='prodImage' type='file' accept='image/png,image/jpeg,image/webp,image/gif'></label>"
            +"<p class='field-title'>Options &amp; prices</p><div id='optionRows'>"+rows+"</div>"
            +"<button type='button' class='btn btn-small btn-light' onclick='addOptionRow()'>+ Add option</button>"
            +"<p class='muted small'>Changing prices only affects new orders. Past orders keep the price they were placed at.</p>"
            +"<div class='admin-actions'><button class='btn' type='submit'>Save changes</button><a class='btn btn-light' href='/admin/products'>Cancel</a></div></form></section>";
        return layout("Products",u,"<p class='eyebrow'>STORE MANAGEMENT</p><h1>Edit product</h1>"+form);
    }

    private static void handleProductUpdate(HttpExchange ex)throws IOException{
        if(!post(ex))return;
        UserSession u=getSession(ex);
        if(u==null||!u.isAdmin){sendJson(ex,403,errorJson("Administrator access required."));return;}
        Map<String,String> b=parseForm(readBody(ex));
        int id;
        try{id=Integer.parseInt(b.getOrDefault("id","").trim());}catch(NumberFormatException e){sendJson(ex,400,errorJson("Product not found."));return;}
        String category=b.getOrDefault("category","").replaceAll("[{}]","").trim();
        String name=b.getOrDefault("name","").replaceAll("[{}]","").trim();
        String desc=b.getOrDefault("description","").trim();
        if(category.isEmpty()||category.length()>80||name.isEmpty()||name.length()>160){sendJson(ex,400,errorJson("Enter a category (up to 80 characters) and a product name (up to 160 characters)."));return;}
        if(desc.length()>300)desc=desc.substring(0,300);
        Map<String,Double> opts;
        try{opts=parseOptions(b.get("options"));}catch(IllegalArgumentException e){sendJson(ex,400,errorJson(e.getMessage()));return;}
        String newImage;
        try{newImage=saveProductImage(b);}catch(IllegalArgumentException e){sendJson(ex,400,errorJson(e.getMessage()));return;}
        try(Connection c=getConn()){
            String oldImage=null;
            try(PreparedStatement p=c.prepareStatement("SELECT image FROM products WHERE id=?")){
                p.setInt(1,id);
                try(ResultSet r=p.executeQuery()){
                    if(!r.next()){deleteOldProductImage(newImage);sendJson(ex,404,errorJson("That product no longer exists."));return;}
                    oldImage=nullToEmpty(r.getString("image"));
                }
            }
            String image=oldImage;
            if(!newImage.isEmpty())image=newImage;
            else if("1".equals(b.get("removeImage")))image="";
            try(PreparedStatement p=c.prepareStatement("UPDATE products SET category=?,name=?,description=?,image=?,prices_json=?,best_seller=? WHERE id=?")){
                p.setString(1,category);p.setString(2,name);p.setString(3,desc);p.setString(4,image);p.setString(5,buildPricesJson(opts));p.setInt(6,"1".equals(b.get("bestSeller"))?1:0);p.setInt(7,id);
                p.executeUpdate();
            }
            if(!image.equals(oldImage))deleteOldProductImage(oldImage);
        }catch(Exception e){sendJson(ex,500,errorJson("Could not update the product. Check your database connection."));return;}
        sendJson(ex,200,"{\"ok\":true}");
    }

    private static void handleProductAdd(HttpExchange ex)throws IOException{
        if(!post(ex))return;
        UserSession u=getSession(ex);
        if(u==null||!u.isAdmin){sendJson(ex,403,errorJson("Administrator access required."));return;}
        Map<String,String> b=parseForm(readBody(ex));
        String category=b.getOrDefault("category","").replaceAll("[{}]","").trim();
        String name=b.getOrDefault("name","").replaceAll("[{}]","").trim();
        String desc=b.getOrDefault("description","").trim();
        if(category.isEmpty()||category.length()>80||name.isEmpty()||name.length()>160){sendJson(ex,400,errorJson("Enter a category (up to 80 characters) and a product name (up to 160 characters)."));return;}
        if(desc.length()>300)desc=desc.substring(0,300);
        Map<String,Double> opts;
        try{opts=parseOptions(b.get("options"));}catch(IllegalArgumentException e){sendJson(ex,400,errorJson(e.getMessage()));return;}
        String imagePath;
        try{imagePath=saveProductImage(b);}catch(IllegalArgumentException e){sendJson(ex,400,errorJson(e.getMessage()));return;}
        try(Connection c=getConn();PreparedStatement p=c.prepareStatement("INSERT INTO products(category,name,description,image,prices_json,best_seller) VALUES(?,?,?,?,?,?)")){
            p.setString(1,category);p.setString(2,name);p.setString(3,desc);p.setString(4,imagePath);p.setString(5,buildPricesJson(opts));p.setInt(6,"1".equals(b.get("bestSeller"))?1:0);
            p.executeUpdate();
        }catch(Exception e){sendJson(ex,500,errorJson("Could not add the product. Check your database connection."));return;}
        sendJson(ex,200,"{\"ok\":true}");
    }

    private static void handleProductDelete(HttpExchange ex)throws IOException{
        if(!post(ex))return;
        UserSession u=getSession(ex);
        if(u==null||!u.isAdmin){sendJson(ex,403,errorJson("Administrator access required."));return;}
        Map<String,String> b=parseForm(readBody(ex));
        try(Connection c=getConn()){
            int id=parseInt(b.get("id"));
            String image="";
            try(PreparedStatement p=c.prepareStatement("SELECT image FROM products WHERE id=?")){p.setInt(1,id);try(ResultSet r=p.executeQuery()){if(r.next())image=nullToEmpty(r.getString("image"));}}
            try(PreparedStatement p=c.prepareStatement("DELETE FROM products WHERE id=?")){p.setInt(1,id);p.executeUpdate();}
            deleteOldProductImage(image);
        }catch(Exception e){sendJson(ex,500,errorJson("Could not delete the product."));return;}
        sendJson(ex,200,"{\"ok\":true}");
    }

    /** Downloads the menu as a text file so it can be loaded into another copy of the system. */
    private static void handleMenuExport(HttpExchange ex)throws IOException{
        StringBuilder sb=new StringBuilder("#MUMO-MENU-1\n");
        try(Connection c=getConn();Statement st=c.createStatement();ResultSet r=st.executeQuery("SELECT * FROM products ORDER BY category, id")){
            while(r.next()){
                String image=nullToEmpty(r.getString("image"));
                if(image.startsWith("/img/"))image="";
                sb.append(clean(r.getString("category"))).append('\t').append(clean(r.getString("name"))).append('\t').append(clean(r.getString("description"))).append('\t').append(clean(image)).append('\t').append(clean(r.getString("prices_json"))).append('\t').append(r.getInt("best_seller")==1?"1":"0").append('\n');
            }
        }catch(SQLException e){sendHtml(ex,"Could not export the menu.");return;}
        byte[] d=sb.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type","text/plain; charset=UTF-8");
        ex.getResponseHeaders().set("Content-Disposition","attachment; filename=\"mumo-menu.txt\"");
        ex.sendResponseHeaders(200,d.length);
        try(OutputStream o=ex.getResponseBody()){o.write(d);}
    }
    private static String clean(String s){return s==null?"":s.replace('\t',' ').replace('\r',' ').replace('\n',' ').trim();}

    /** Loads a menu file made by the export above. Products that already exist (same category and name) are skipped. */
    private static void handleMenuImport(HttpExchange ex)throws IOException{
        if(!post(ex))return;
        UserSession u=getSession(ex);
        if(u==null||!u.isAdmin){sendJson(ex,403,errorJson("Administrator access required."));return;}
        String data=parseForm(readBody(ex)).getOrDefault("data","");
        int added=0,skipped=0,bad=0;
        try(Connection c=getConn()){
            for(String line:data.split("\\r?\\n")){
                if(line.isBlank()||line.startsWith("#"))continue;
                String[] f=line.split("\t",-1);
                if(f.length<5||f[0].isBlank()||f[1].isBlank()||parsePrices(f[4]).isEmpty()||f[0].length()>80||f[1].length()>160){bad++;continue;}
                boolean exists;
                try(PreparedStatement p=c.prepareStatement("SELECT id FROM products WHERE category=? AND name=?")){p.setString(1,f[0]);p.setString(2,f[1]);try(ResultSet r=p.executeQuery()){exists=r.next();}}
                if(exists){skipped++;continue;}
                try(PreparedStatement p=c.prepareStatement("INSERT INTO products(category,name,description,image,prices_json,best_seller) VALUES(?,?,?,?,?,?)")){p.setString(1,f[0]);p.setString(2,f[1]);p.setString(3,f[2]);p.setString(4,f[3]);p.setString(5,f[4]);p.setInt(6,f.length>5&&"1".equals(f[5].trim())?1:0);p.executeUpdate();added++;}
            }
        }catch(Exception e){sendJson(ex,500,errorJson("Could not import the menu: "+e.getMessage()));return;}
        sendJson(ex,200,"{\"ok\":true,\"added\":"+added+",\"skipped\":"+skipped+",\"invalid\":"+bad+"}");
    }

    /** Lets the My Orders page check the latest status of the signed-in customer's orders. */
    private static void handleMyOrderStatuses(HttpExchange ex)throws IOException{
        UserSession u=getSession(ex);
        if(u==null){sendJson(ex,401,errorJson("Please sign in."));return;}
        StringBuilder sb=new StringBuilder("{\"ok\":true,\"orders\":[");
        try(Connection c=getConn();PreparedStatement p=c.prepareStatement("SELECT id,status FROM orders WHERE user_id=? ORDER BY id")){
            p.setInt(1,u.id);
            try(ResultSet r=p.executeQuery()){
                boolean first=true;
                while(r.next()){
                    if(!first)sb.append(',');
                    first=false;
                    sb.append("{\"id\":").append(r.getInt("id")).append(",\"status\":").append(json(r.getString("status"))).append('}');
                }
            }
        }catch(Exception e){sendJson(ex,500,errorJson("Could not load order statuses."));return;}
        sb.append("]}");
        ex.getResponseHeaders().set("Cache-Control","no-store");
        sendJson(ex,200,sb.toString());
    }

    private static List<BagItem> parseBagItems(String raw){List<BagItem> out=new ArrayList<>();Matcher m=Pattern.compile("\\{([^{}]*)}").matcher(raw);while(m.find()){String obj=m.group(1);int id=parseInt(jsonField(obj,"productId"));int qty=parseInt(jsonField(obj,"qty"));String name=jsonField(obj,"name"),size=jsonField(obj,"size");if(id>0&&qty>0&&!size.isBlank())out.add(new BagItem(id,name,size,qty,0));}return out;}
    private static String jsonField(String obj,String key){Matcher m=Pattern.compile("\\\""+Pattern.quote(key)+"\\\"\\s*:\\s*(?:\\\"((?:\\\\.|[^\\\"])*)\\\"|(-?\\d+))").matcher(obj);if(!m.find())return "";return m.group(1)!=null?m.group(1).replace("\\\"","\"").replace("\\\\","\\"):m.group(2);}
    private static Map<String,Double> parsePrices(String raw){Map<String,Double> out=new LinkedHashMap<>();if(raw==null)return out;Matcher m=Pattern.compile("\\\"([^\\\"]+)\\\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)").matcher(raw);while(m.find())out.put(m.group(1),Double.parseDouble(m.group(2)));return out;}
    private static void handleStatic(HttpExchange ex)throws IOException{String path=ex.getRequestURI().getPath();String rel=path.startsWith("/public/")?path.substring(1):"public"+path;Path base=Paths.get("public").toAbsolutePath().normalize(),file=Paths.get(rel).toAbsolutePath().normalize();if(!file.startsWith(base)||!Files.isRegularFile(file)){ex.sendResponseHeaders(404,-1);return;}String n=file.toString().toLowerCase();String mime=n.endsWith(".css")?"text/css; charset=UTF-8":n.endsWith(".js")?"application/javascript; charset=UTF-8":n.endsWith(".png")?"image/png":n.endsWith(".jpg")||n.endsWith(".jpeg")?"image/jpeg":n.endsWith(".webp")?"image/webp":n.endsWith(".svg")?"image/svg+xml":"application/octet-stream";byte[] data=Files.readAllBytes(file);ex.getResponseHeaders().set("Content-Type",mime);ex.sendResponseHeaders(200,data.length);try(OutputStream o=ex.getResponseBody()){o.write(data);}}

    private static boolean post(HttpExchange ex)throws IOException{if(!"POST".equalsIgnoreCase(ex.getRequestMethod())){sendJson(ex,405,errorJson("POST required."));return false;}return true;}
    private static boolean isSecure(HttpExchange ex){String p=ex.getRequestHeaders().getFirst("X-Forwarded-Proto");return p!=null&&p.toLowerCase(Locale.ROOT).startsWith("https");}
    private static void setSession(HttpExchange ex,UserSession u)throws SQLException{
        byte[] raw=new byte[24];new SecureRandom().nextBytes(raw);
        String id=Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        try(Connection c=getConn();PreparedStatement p=c.prepareStatement("INSERT INTO sessions(id,user_id) VALUES(?,?)")){p.setString(1,id);p.setInt(2,u.id);p.executeUpdate();}
        ex.getResponseHeaders().add("Set-Cookie","MUMO_SID="+id+"; Path=/; Max-Age=2592000; HttpOnly; SameSite=Lax"+(isSecure(ex)?"; Secure":""));
    }
    private static UserSession getSession(HttpExchange ex){
        String id=getCookie(ex,"MUMO_SID");
        if(id==null||id.isEmpty()||id.length()>64)return null;
        try(Connection c=getConn();PreparedStatement p=c.prepareStatement("SELECT u.* FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.id=? AND s.created_at > (NOW() - INTERVAL 30 DAY)")){
            p.setString(1,id);
            try(ResultSet r=p.executeQuery()){
                if(r.next())return new UserSession(r.getInt("id"),r.getString("name"),r.getString("email"),nullToEmpty(r.getString("phone")),nullToEmpty(r.getString("address")),r.getInt("is_admin")==1);
            }
        }catch(SQLException e){System.err.println("Could not read session: "+e.getMessage());}
        return null;
    }
    private static String getCookie(HttpExchange ex,String key){List<String> hs=ex.getRequestHeaders().get("Cookie");if(hs==null)return null;for(String h:hs)for(String part:h.split(";")){String[] kv=part.trim().split("=",2);if(kv.length==2&&kv[0].equals(key))return kv[1];}return null;}
    private static String readBody(HttpExchange ex)throws IOException{try(InputStream in=ex.getRequestBody()){return new String(in.readAllBytes(),StandardCharsets.UTF_8);}}
    private static Map<String,String> parseForm(String raw){Map<String,String> m=new HashMap<>();if(raw==null)return m;for(String p:raw.split("&")){String[] kv=p.split("=",2);if(kv.length==2)m.put(URLDecoder.decode(kv[0],StandardCharsets.UTF_8),URLDecoder.decode(kv[1],StandardCharsets.UTF_8));}return m;}
    private static void sendHtml(HttpExchange ex,String html)throws IOException{byte[] d=html.getBytes(StandardCharsets.UTF_8);ex.getResponseHeaders().set("Content-Type","text/html; charset=UTF-8");ex.sendResponseHeaders(200,d.length);try(OutputStream o=ex.getResponseBody()){o.write(d);}}
    private static void sendJson(HttpExchange ex,int status,String json)throws IOException{byte[] d=json.getBytes(StandardCharsets.UTF_8);ex.getResponseHeaders().set("Content-Type","application/json; charset=UTF-8");ex.sendResponseHeaders(status,d.length);try(OutputStream o=ex.getResponseBody()){o.write(d);}}
    private static void redirect(HttpExchange ex,String to)throws IOException{ex.getResponseHeaders().set("Location",to);ex.sendResponseHeaders(302,-1);}
    private static String errorJson(String msg){return "{\"ok\":false,\"error\":"+json(msg)+"}";}
    private static String json(String s){if(s==null)return "null";return "\""+s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r").replace("\t","\\t")+"\"";}
    private static String phoneField(String id,String stored){
        return "<div class='phone-input'><span class='phone-prefix'>+63</span><input id='"+id+"' type='tel' inputmode='numeric' maxlength='10' pattern='9[0-9]{9}' placeholder='9171234567' title='Enter exactly 10 digits starting with 9' value='"+esc(localPhone(stored))+"' required oninput='digitsOnly(this)'></div>";
    }
    private static String localPhone(String s){
        if(s==null)return "";
        String d=s.replaceAll("\\D","");
        if(d.length()==12&&d.startsWith("63"))d=d.substring(2);
        else if(d.length()==11&&d.startsWith("0"))d=d.substring(1);
        return d.length()==10&&d.startsWith("9")?d:"";
    }
    private static String js(String s){return json(s==null?"":s);}
    private static String esc(String s){if(s==null)return "";return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");}
    private static String nullToEmpty(String s){return s==null?"":s;}
    private static String normalizeImg(String s){if(s==null||s.isBlank())return "";if(s.startsWith("http://")||s.startsWith("https://")||s.startsWith("/"))return s;return "/public/"+s;}
    private static String money(double n){return new DecimalFormat("#,##0.00").format(n);}
    private static int parseInt(String s){try{return Integer.parseInt(s);}catch(Exception e){return 0;}}
    private static String sha256(String s)throws Exception{byte[] hash=MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));StringBuilder b=new StringBuilder();for(byte x:hash)b.append(String.format("%02x",x));return b.toString();}
    private static byte[] pbkdf2(String pw,byte[] salt,int iterations)throws Exception{return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(pw.toCharArray(),salt,iterations,256)).getEncoded();}
    private static String hashPassword(String pw)throws Exception{
        byte[] salt=new byte[16];new SecureRandom().nextBytes(salt);
        return "pbkdf2$120000$"+Base64.getEncoder().encodeToString(salt)+"$"+Base64.getEncoder().encodeToString(pbkdf2(pw,salt,120000));
    }
    private static boolean verifyPassword(String pw,String stored)throws Exception{
        if(stored==null)return false;
        if(stored.startsWith("pbkdf2$")){
            String[] p=stored.split("\\$");
            if(p.length!=4)return false;
            return MessageDigest.isEqual(pbkdf2(pw,Base64.getDecoder().decode(p[2]),Integer.parseInt(p[1])),Base64.getDecoder().decode(p[3]));
        }
        return MessageDigest.isEqual(sha256(pw).getBytes(StandardCharsets.UTF_8),stored.getBytes(StandardCharsets.UTF_8));
    }
    private static boolean loginBlocked(String key){long[] f=LOGIN_FAILS.get(key);if(f==null)return false;if(System.currentTimeMillis()-f[1]>10*60*1000L){LOGIN_FAILS.remove(key);return false;}return f[0]>=5;}
    private static void loginFailed(String key){long now=System.currentTimeMillis();LOGIN_FAILS.merge(key,new long[]{1,now},(o,n)->now-o[1]>10*60*1000L?new long[]{1,now}:new long[]{o[0]+1,o[1]});}
    private static String receiptPayload(ResultSet r)throws SQLException{String items=r.getString("items_json");return "{\"code\":"+json(r.getString("order_code"))+",\"date\":"+json(r.getString("created_at"))+",\"customer\":"+json(r.getString("customer_name"))+",\"phone\":"+json(r.getString("customer_phone"))+",\"fulfillment\":"+json(r.getString("fulfillment"))+",\"address\":"+json(r.getString("delivery_address"))+",\"payment\":"+json(r.getString("payment_method"))+",\"ref\":"+json(r.getString("payment_ref"))+",\"subtotal\":"+r.getDouble("subtotal")+",\"deliveryFee\":"+r.getDouble("delivery_fee")+",\"total\":"+r.getDouble("total")+",\"status\":"+json(r.getString("status"))+",\"items\":"+items+"}";}
}