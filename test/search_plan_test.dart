import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/main.dart';
void main() {
  test('encode Chinese query', () {
    final r=resolveSearch('圆锥曲线',defaultRules[0],defaultRules);
    expect(r.url, contains('%E5%9C%86'));
  });
  test('honor alias', () {
    final r=resolveSearch('b 椭圆',defaultRules[0],defaultRules);
    expect(r.rule.id,'bilibili');
  });
  test('reject missing placeholder', () {
    final r=SearchRule(id:'x',name:'Test',alias:'x',urlTemplate:'https://example.com',mode:'system');
    expect(validateRule(r),isNotNull);
  });
  test('invalid query throws', () {
    expect(()=>resolveSearch(' ',defaultRules[0],defaultRules),throwsFormatException);
  });
}
