import sys, os, glob
# usage: mkproj.py out_dir name defines refs_csv src_include... [--exclude pattern]
out, name, defines, refs = sys.argv[1:5]
rest = sys.argv[5:]
inc = [r for r in rest if not r.startswith('!')]
exc = [r[1:] for r in rest if r.startswith('!')]
os.makedirs(out, exist_ok=True)
items = "\n".join(f'<Compile Include="{i}" />' for i in inc) + "\n" + "\n".join(f'<Compile Remove="{e}" />' for e in exc)
refx = "\n".join(f'<Reference Include="{os.path.splitext(os.path.basename(r))[0]}"><HintPath>{r}</HintPath><Private>false</Private></Reference>' for r in refs.split(',') if r)
open(f"{out}/{name}.csproj","w").write(f'''<Project Sdk="Microsoft.NET.Sdk">
<PropertyGroup><TargetFramework>net48</TargetFramework><AssemblyName>{name}</AssemblyName>
<EnableDefaultCompileItems>false</EnableDefaultCompileItems><AllowUnsafeBlocks>true</AllowUnsafeBlocks>
<LangVersion>9.0</LangVersion><Nullable>disable</Nullable><NoWarn>CS0618;CS0612;CS0649;CS0414;CS0169;CS0067;CS1591;CS0672;CS0108;CS0809</NoWarn>
<DefineConstants>{defines}</DefineConstants><GenerateAssemblyInfo>false</GenerateAssemblyInfo><OutputPath>{out}/bin</OutputPath>
<AppendTargetFrameworkToOutputPath>false</AppendTargetFrameworkToOutputPath><ProduceReferenceAssembly>false</ProduceReferenceAssembly>
<TreatWarningsAsErrors>false</TreatWarningsAsErrors></PropertyGroup>
<ItemGroup>{items}</ItemGroup>
<ItemGroup>{refx}</ItemGroup>
<ItemGroup><PackageReference Include="Microsoft.NETFramework.ReferenceAssemblies" Version="1.0.3" PrivateAssets="all" /></ItemGroup>
</Project>''')
