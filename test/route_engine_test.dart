import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/route_engine.dart';
import 'package:omniflow/src/services/route_repository.dart';

void main() {
  test('live alias preview selects Google but ignores unknown or disabled source', () {
    const engine = RouteEngine();
    expect(engine.aliasForInput('g 数学', defaultRules)?.name, 'Google');
    expect(engine.aliasForInput('g', defaultRules)?.id, 'google');
    expect(engine.aliasForInput('G   mathematics', defaultRules)?.id, 'google');
    expect(engine.aliasForInput('unknown 数学', defaultRules), isNull);
    final disabled = defaultRules.map((e) =>
      e.id == 'google' ? e.copyWith(enabled: false) : e).toList();
    expect(engine.aliasForInput('g math', disabled), isNull);
  });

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
  test('不含关键词占位符的静态 URL 允许使用', () {
    final bad=defaultRules[0].copyWith(urlTemplate:'https://example.org');
    expect(RouteRule.validationError(bad),isNull);
  });
  test('指定 App 没有包名失败', () {
    final bad=defaultRules[0].copyWith(mode:OpenMode.specifiedApp,clearPackage:true);
    expect(RouteRule.validationError(bad),isNotNull);
  });
  test('bilibili 等自定义 Scheme 可以生成查询 URL', () {
    final rule=defaultRules[2].copyWith(urlTemplate:'bilibili://search?keyword={query}',
      mode:OpenMode.specifiedApp,packageName:'com.bilibili.app.in');
    expect(RouteRule.validationError(rule),isNull);
    final result=engine.resolve('圆锥曲线',rule,[rule]);
    expect(result.url,startsWith('bilibili://search?keyword='));
  });
  test('无别名的规则有效', () {
    expect(RouteRule.validationError(defaultRules[0].copyWith(alias:'')),isNull);
  });
  test('Activity 不传递搜索词', () {
    final rule=RouteRule(id:'activity',name:'微信搜索',alias:'',urlTemplate:'',
      mode:OpenMode.specifiedApp, actionType:RouteActionType.activity,
      packageName:'com.tencent.mm',targetClass:'com.tencent.mm.plugin.fts.ui.FTSMainUI');
    expect(RouteRule.validationError(rule),isNull);
    expect(engine.resolve('',rule,[rule]).url,'');
  });
  test('不安全的 Scheme 被拒绝', () {
    expect(RouteRule.validationError(defaultRules[0].copyWith(urlTemplate:'javascript:alert(1)')),isNotNull);
    expect(RouteRule.validationError(defaultRules[0].copyWith(urlTemplate:'intent://example')),isNotNull);
  });
  test('旧 schema v1 配置兼容', () {
    final legacy='{"schemaVersion":1,"rules":[{"id":"old","name":"旧规则",'
      '"alias":"g","urlTemplate":"https://example.org/?q={query}","mode":"system"}]}';
    final rules=RouteRepository.decode(legacy);
    expect(rules.single.actionType,RouteActionType.url);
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
    expect(()=>RouteRepository.decode('{"schemaVersion":3,"rules":[]}'),throwsFormatException);
  });
}
