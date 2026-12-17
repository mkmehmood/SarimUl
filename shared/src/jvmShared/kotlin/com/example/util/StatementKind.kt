package com.example.util

/** Which web statement a share belongs to (web `exportEntityToPDF` / `exportCustomerToPDF` / rep statement). */
enum class StatementKind(val pdfTitle: String, val urduTitle: String, val filePrefix: String, val greeting: String) {
  ENTITY("Account Statement", "اکاؤنٹ اسٹیٹمنٹ", "Entity_Statement", "Account of"),
  CUSTOMER("Customer Account Statement", "کسٹمر اکاؤنٹ اسٹیٹمنٹ", "Customer_Statement", "Billed to"),
  REP("Rep Customer Account Statement", "ریپ کسٹمر اکاؤنٹ اسٹیٹمنٹ", "Rep_Customer_Statement", "Billed to"),
}
