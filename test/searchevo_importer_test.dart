import 'dart:convert';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/import/searchevo_importer.dart';

void main(){
  const importer=SearchEvoImporter();
  final fixture=jsonEncode({
    'version':3,
    'search':[
      {'name':'B站','url':'bilibili://search?keyword=%s', 'pkgName':'com.bilibili.app.in','tag':''},
      {'name':'Kagi','url':'https://kagi.com/search?q=%q','pkgName':'','tag':''},
      {'name':'B站','url':'bilibili://search?keyword=%s', 'pkgName':'com.bilibili.app.in','tag':''},
      {'name':'微信搜索','url':'','pkgName':'com.tencent.mm','targetClass':'com.tencent.mm.plugin.fts.ui.FTSMainUI','tag':''},
      {'name':'无效','url':'','pkgName':'','tag':''},
      {'name':'受限','url':'javascript:alert(1)','pkgName':'','tag':''},
    ],
  });
  test('SearchEvo 两类占位符统一转换',(){
    final items=importer.decodeInfoJson(fixture);
    expect(items[0].rule!.urlTemplate,'bilibili://search?keyword={query}');
    expect(items[1].rule!.urlTemplate,'https://kagi.com/search?q={query}');
  });
  test('重复规则默认未选',(){
    final items=importer.decodeInfoJson(fixture);
    expect(items[2].defaultSelected,false);
    expect(items[2].warnings.join(),contains('重复'));
  });
  test('只有 Activity 的动作需要用户显式勾选',(){
    final items=importer.decodeInfoJson(fixture);
    expect(items[3].rule!.actionType,RouteActionType.activity);
    expect(items[3].defaultSelected,false);
    expect(items[4].rule,isNull);
    expect(items[5].rule,isNull);
  });
  test('合并保留现有配置且不复制相同目标',(){
    final items=importer.decodeInfoJson(fixture);
    final merged=SearchEvoImporter.merge(defaultRules,items,{0,1,2});
    expect(merged.length,defaultRules.length+2);
    expect(merged.last.alias,'');
  });
  test('校验错误结构',(){
    expect(()=>importer.decodeInfoJson('{"search":[]}'),throwsFormatException);
  });
}
