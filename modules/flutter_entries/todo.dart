import 'package:flutter/material.dart';
import 'package:omniflow/src/todos/todos_page.dart';
void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(MaterialApp(debugShowCheckedModeBanner: false, home: const TodosPage()));
}
