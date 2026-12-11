# Mumo - Crumbs and Coffee

Online food-order system for a small cafe, written in **Java** (built-in `HttpServer`, JDBC) with a **MySQL** database.

## Features
- Menu with categories, sizes and search
- Guest browsing; account required to place an order
- Bag per customer, pickup or Lalamove delivery (fee quoted by distance), receipts
- My Orders with live status updates
- Admin: all orders (search, update status, delete) and product add / delete

## Requirements
- JDK 21 or newer
- MySQL Server (create a database named `foodorder`; tables are created automatically)
- MySQL Connector/J jar in the `lib/` folder (included)

## Setup
1. Copy `config.example.properties` to `config.properties` and enter your MySQL password.
2. Create the database once in MySQL Workbench: `CREATE DATABASE IF NOT EXISTS foodorder;`
3. Run `MumoServer` from VS Code (or compile and run with `lib/*` on the classpath).
4. Open http://localhost:8080

## Making an admin
Register an account on the website, then run in MySQL Workbench:

```sql
USE foodorder;
UPDATE users SET is_admin = 1 WHERE email = 'your-email@example.com';
```

Log out and log in again.