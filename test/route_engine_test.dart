import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/route_engine.dart';
import 'package:omniflow/src/services/route_repository.dart';

void main() {
  const engine = RouteEngine();
  test('点击快捷方式：中文编码', () {
    final result = engine.resolve('圆锥曲线', defaultRules[2], defaultRules, honorAliases: false);
    expect(result.rule.id, 'bilibili');
    expect(result.url, contains('%E5%9C%86'));
  });
  test('回车：前缀切换目标', () {
    final result = engine.resolve('zh 基本不等式', defaultRules[0], defaultRules);
    expect(result.rule.id, 'zhihu');
    expect(result.query, '基本不等式');
  });
  test('不认识的前缀按普通搜索词处理', () {
    final result = engine.resolve('unknown query', defaultRules[0], defaultRules);
    expect(result.rule.id, 'google');
    expect(result.query, 'unknown query');
  });
  test('完整 HTTPS URL 直接打开且沿用目标模式', () {
    final result=engine.resolve('https://example.org/a?q=1',defaultRules[0],defaultRules);
    expect(result.url, 'https://example.org/a?q=1');
  });
  test('空关键词会报错', () {
    expect(()=>engine.resolve(' ',defaultRules[0],defaultRules),throwsFormatException);
  });
  test('规则缺少占位符失败', () {
    final bad=defaultRules[0].copyWith(urlTemplate:'https://example.org');
    expect(RouteRule.validationError(bad),contains('{query}'));
  });
  test('指定 App 没有包名失败', () {
    final bad=defaultRules[0].copyWith(mode:OpenMode.specifiedApp,clearPackage:true);
    expect(RouteRule.validationError(bad),isNotNull);
  });
  test('JSON 配置往返', () {
    final text=RouteRepository.encode(defaultRules);
    final read=RouteRepository.decode(text);
    expect(read.length,4);
    expect(read[0].urlTemplate,defaultRules[0].urlTemplate);
  });
  test('重复前缀被禁止', () {
    expect(()=>RouteRepository.validateAll([defaultRules[0],defaultRules[1].copyWith(alias:'G')]),throwsFormatException);
  });
  test('不支持的 Schema 被拒绝', () {
    expect(()=>RouteRepository.decode('{"schemaVersion":2,"rules":[]}'),throwsFormatException);
  });
}
